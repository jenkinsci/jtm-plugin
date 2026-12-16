#!/usr/bin/env node
/**
 * End-to-end smoke test in headless Chromium (software WebGL).
 *
 *   npm run smoke                       # builds first
 *   SMOKE_SHOTS=/tmp/shots npm run smoke  # also writes screenshots
 *
 * Covers the core workflow: run archive → selector → run → portal back →
 * gate into a run → doors → station → diagnostics (screenshot, logs) → close.
 * Software rendering is slow (~20 fps), so movement waits on conditions
 * rather than fixed times.
 */
import { mkdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { chromium } from 'playwright';
import { preview } from 'vite';

const shots = process.env.SMOKE_SHOTS;
if (shots) mkdirSync(shots, { recursive: true });

const server = await preview({ preview: { port: 0, strictPort: false, open: false }, logLevel: 'warn' });
const url = server.resolvedUrls.local[0];
const browser = await chromium.launch({ args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
// SMOKE_VIEWPORT=960x600: fewer pixels per frame for slow CI hosts (software WebGL)
const [VW, VH] = (process.env.SMOKE_VIEWPORT ?? '1440x900').split('x').map(Number);
const [CX, CY] = [Math.round(VW / 2), Math.round(VH / 2)];
// SMOKE_TIME_FACTOR=4: every wait is that much longer (few fps → slow walking, slow loads)
const F = Number(process.env.SMOKE_TIME_FACTOR ?? 1) || 1;
const T = (ms) => ms * F;
const page = await browser.newPage({ viewport: { width: VW, height: VH } });
page.setDefaultTimeout(T(30000));
// Lets a test simulate a real browser refusing pointer lock (e.g. after Esc).
await page.addInitScript(() => {
  const orig = Element.prototype.requestPointerLock;
  Element.prototype.requestPointerLock = function (...a) {
    return window.__denyLock ? Promise.reject(new DOMException('denied', 'NotAllowedError')) : orig.apply(this, a);
  };
});
await page.context().grantPermissions(['clipboard-read', 'clipboard-write']);
const pageErrors = [];
page.on('pageerror', (e) => pageErrors.push(String(e)));
page.on('console', (m) => m.type() === 'error' && pageErrors.push(m.text()));

let failures = 0;
const check = (ok, msg) => {
  console.log(`${ok ? '✓' : '✗'} ${msg}`);
  if (!ok) failures++;
};
/** Screenshots are for diagnosis only: one that takes too long (slow software WebGL) is
 *  skipped and logged, it does not fail the smoke test. */
const snap = async (pg, name) => {
  if (!shots) return;
  try {
    await pg.screenshot({ path: join(shots, `${name}.png`), timeout: T(60000) });
  } catch (e) {
    console.log(`  (screenshot ${name} skipped: ${String(e.message).split('\n')[0]})`);
  }
};
const shot = (name) => snap(page, name);
const info = () =>
  page.evaluate(() => {
    const f = window.__facility;
    return { state: f.state, level: f.level?.title, x: f.player.x, z: f.player.z, area: f.level?.areaAt(f.player.x, f.player.z) };
  });
const until = async (pred, ms = T(20000)) => {
  const t0 = Date.now();
  while (Date.now() - t0 < ms) {
    if (await pred(await info())) return true;
    await page.waitForTimeout(100);
  }
  return false;
};
const teleport = (x, z, yaw) => page.evaluate(([x, z, yaw]) => window.__facility.player.teleport(x, z, yaw), [x, z, yaw]);
/** Waits until the HUD interaction prompt contains `text` (the ray needs a rendered frame). */
const waitPrompt = (text) =>
  page.waitForFunction((t) => {
    const p = document.querySelector('.hud-prompt');
    return p && !p.hidden && p.textContent.includes(t);
  }, text, { timeout: T(10000) }).then(() => true, () => false);
/** Teleports to the standing spot of a test / console (Level.locate). */
const goTo = (id) =>
  page.evaluate((id) => {
    const p = window.__facility.level.locate(id);
    if (p) window.__facility.player.teleport(p.x, p.z, p.yaw);
    return !!p;
  }, id);
const walkUntil = async (pred) => {
  await page.keyboard.down('KeyW');
  const ok = await until(pred);
  await page.keyboard.up('KeyW');
  return ok;
};

try {
  await page.goto(url);
  await until((i) => i.state === 'menu');
  // How fast this machine renders (software WebGL): explains timeouts on slow CI hosts
  const gl = await page.evaluate(async () => {
    const c = document.createElement('canvas').getContext('webgl2');
    const ext = c?.getExtension('WEBGL_debug_renderer_info');
    const renderer = ext ? c.getParameter(ext.UNMASKED_RENDERER_WEBGL) : c ? c.getParameter(c.RENDERER) : 'no WebGL2';
    let frames = 0;
    const t0 = performance.now();
    await new Promise((done) => {
      const tick = () => (++frames, performance.now() - t0 < 2000 ? requestAnimationFrame(tick) : done());
      requestAnimationFrame(tick);
    });
    return { renderer, fps: Math.round((frames * 1000) / (performance.now() - t0)) };
  });
  console.log(`  ${VW}×${VH}, WebGL: ${gl.renderer}, ~${gl.fps} fps, ${(await import('node:os')).availableParallelism()} CPUs`);
  await shot('01-start');
  await page.mouse.click(CX, CY);
  check(await until((i) => i.state === 'playing'), 'enter run archive (pointer lock)');
  check((await info()).level === 'Run Archive', 'starts in the run archive');
  await shot('02-archive');

  // Console → run selector → filter → Enter
  await teleport(-7, 4.15, 0);
  check(await waitPrompt('Browse all runs'), 'console prompt shown');
  await page.keyboard.press('KeyE');
  await page.waitForTimeout(300);
  check(await page.locator('.runarchive').isVisible(), 'run selector opens');
  await page.keyboard.type('vat');
  await page.waitForTimeout(200);
  check((await page.locator('.runarchive .runsel-row').count()) === 2, 'filter "vat" shows 2 runs (E did not leak into the search)');
  await shot('03-selector');
  await page.keyboard.press('Enter');
  check(await until((i) => i.state === 'playing' && i.level?.startsWith('#12 ')), 'Enter opens run #12');

  // Portal back to the archive
  await teleport(0, 5.4, Math.PI);
  check(await walkUntil((i) => i.state !== 'playing'), 'walking into the exit portal starts a transition');
  check(await until((i) => i.state === 'playing' && i.level === 'Run Archive'), 'back in the run archive');

  // East side door → corridor with the next five (older) runs, west door back
  await teleport(9, -1, -Math.PI / 2);
  check(await walkUntil((i) => i.state !== 'playing'), 'walking through the east door starts a transition');
  check(await until((i) => i.state === 'playing' && i.level === 'Run Archive · runs 6–10'), 'east door leads to the corridor with runs 6–10');
  check(await goTo('shop-backend-main-410'), 'next corridor has a gate for run #410');
  await shot('04-corridor');
  await teleport(-9, -1, Math.PI / 2);
  check(await walkUntil((i) => i.state !== 'playing'), 'walking through the west door starts a transition');
  check(await until((i) => i.state === 'playing' && i.level === 'Run Archive'), 'west door leads back to the newest runs');
  check((await info()).x > 6, 'arrives at the east door it came through');

  // Gate of the fourth newest run (#412, gate x = 4)
  await teleport(4, -3.5, 0);
  await page.waitForTimeout(300);
  await shot('04-gates');
  check(await walkUntil((i) => i.state !== 'playing'), 'walking into a gate starts a transition');
  check(await until((i) => i.state === 'playing' && i.level?.startsWith('#412 ')), 'gate opens run #412');
  await page.waitForTimeout(400);
  await shot('05-hub');

  // Doors: hub → spine → first sector (east side, door at x = 2)
  await teleport(0, -4.5, 0);
  check(await walkUntil((i) => i.area === 'Main Corridor' && i.z < -9), 'hub door opens into the main corridor');
  // Centre (z) of the first sector east of the corridor = its door
  const doorZ = await page.evaluate(() => {
    const l = window.__facility.level;
    const inSector = (z) => l.areaAt(3, z)?.startsWith('Sector');
    let z = -7.5;
    while (!inSector(z) && z > -60) z -= 0.1;
    const top = z;
    while (inSector(z)) z -= 0.1;
    return (top + z) / 2;
  });
  await teleport(0.5, doorZ, -Math.PI / 2); // face east (+X)
  check(await walkUntil((i) => i.area?.startsWith('Sector')), 'sector door opens from the corridor');
  await shot('06-sector');

  // API failure: diagnostics + logs
  check(await goTo('TC-117'), 'TC-117 has a station');
  check(await waitPrompt('capturePayment'), 'station prompt shown');
  await page.keyboard.press('KeyE');
  await page.waitForTimeout(500);
  check(await page.locator('.diag').first().isVisible(), 'E opens diagnostics');
  check((await page.locator('.diag-title h2').innerText()).includes('capturePayment'), 'diagnostics shows the API test');
  await page.click('[data-tab="1"]');
  await page.waitForTimeout(600);
  const logInfo = await page.locator('.logv-info').innerText();
  check(/652\/652 lines · 7 error lines/.test(logInfo), `service log loaded and classified (${logInfo})`);
  await page.keyboard.press('KeyL');
  await page.waitForTimeout(500);
  await shot('07-logs');
  await page.click('.logv-filter');
  await page.keyboard.type('capture');
  await page.waitForTimeout(300);
  check(await page.locator('.diag').first().isVisible(), 'typing "capture" (contains E) in the filter keeps diagnostics open');
  await page.keyboard.press('Escape');
  check(await until((i) => i.state === 'playing' || i.state === 'menu', T(3000)), 'Esc closes diagnostics');

  // UI failure: screenshot present and loaded
  await page.mouse.click(CX, CY);
  await until((i) => i.state === 'playing', T(10000));
  await goTo('TC-311');
  check(await waitPrompt('guestCheckout'), 'e2e station prompt shown');
  await page.keyboard.press('KeyE');
  await page.waitForTimeout(800);
  const imgOk = await page.evaluate(() => {
    const img = document.querySelector('[data-shot-img]');
    return !!img && img.complete && img.naturalWidth > 0;
  });
  check(imgOk, 'e2e screenshot loads in diagnostics');
  await shot('08-e2e');
  await page.keyboard.press('KeyE');
  await until((i) => i.state !== 'diagnostics', T(3000));

  // Large run: sectors, run index list, list → details → list
  await page.evaluate(() => window.__facility.enterRun('shop-platform-nightly-full-88'));
  check(await until((i) => i.level?.startsWith('#88 ')), 'large run (#88, 227 results) loads');
  const located = await page.evaluate(async () => {
    const run = await window.__facility.source.loadRun('shop-platform-nightly-full-88');
    const fails = run.results.filter((r) => r.status === 'FAILED');
    return { fails: fails.length, located: fails.filter((r) => window.__facility.level.locate(r.testCaseId)).length };
  });
  check(located.fails === 22 && located.located === 22, `every failure has a location (${located.located}/${located.fails})`);
  if ((await info()).state !== 'playing') {
    await page.mouse.click(CX, CY);
    await until((i) => i.state === 'playing', T(10000));
  }
  await page.waitForTimeout(800);
  await shot('09-large-hub');
  const fpsLarge = await page.locator('[data-fps]').innerText();
  await goTo('run-index');
  check(await waitPrompt('Open run index'), 'run index console prompt');
  await page.keyboard.press('KeyE');
  await page.waitForTimeout(400);
  check((await page.locator('.testlist .runsel-row').count()) === 22, 'run index opens filtered to the 22 failures');
  await shot('10-run-index');
  await page.keyboard.press('ArrowDown');
  await page.keyboard.press('Enter');
  await page.waitForTimeout(400);
  check((await info()).state === 'diagnostics', 'Enter opens the selected failure');
  await page.keyboard.press('Escape');
  await page.waitForTimeout(300);
  check((await info()).state === 'list' && (await page.locator('.testlist .runsel-row.sel').count()) === 1, 'closing diagnostics returns to the list (selection kept)');

  // Esc fallback: browser refuses to re-capture the mouse → compact hint, not the pause screen
  await page.evaluate(() => (window.__denyLock = true));
  await page.keyboard.press('Escape');
  await page.waitForTimeout(300);
  check(await page.locator('.screen.compact').isVisible(), 'Esc with refused pointer lock shows the compact "click to continue" hint');
  check(await page.locator('.hud').isVisible(), 'HUD stays visible behind the hint');
  await page.evaluate(() => (window.__denyLock = false));
  await page.mouse.click(CX, CY);
  check(await until((i) => i.state === 'playing', T(10000)), 'one click continues');

  // Walk the whole corridor to the far end and look at a sector
  const sectorPose = await page.evaluate(() => window.__facility.level.locate('sector:Payment'));
  check(!!sectorPose, 'sector console located');
  await goTo('sector:Payment');
  await page.waitForTimeout(500);
  await shot('11-sector-console');
  console.log(`  fps in large run (software rendering): ${fpsLarge}`);

  // ---------------------------------------------------------- iteration 4: workflow
  const RUN88 = 'shop-platform-nightly-full-88';
  const tri = (id) => page.evaluate(([run, id]) => window.__facility.triage.get(run, id), [RUN88, id]);
  const route = await page.evaluate(() => window.__facility.level.route);
  check(route.length === 22, `failure route covers all 22 failures (${route.length})`);
  check((await page.locator('[data-triage]').first().innerText()).includes('0/22'), 'HUD shows triage 0/22');

  // Door signage at eye level / blade signs in the corridor
  const firstEast = await page.evaluate(() => window.__facility.level.map.areas.find((a) => a.minX === 2));
  const aisleZ = (firstEast.minZ + firstEast.maxZ) / 2;
  await teleport(0, -7.6, 0); // corridor entrance, looking north
  await page.waitForTimeout(500);
  await shot('12-corridor-signs');
  await teleport(0, aisleZ - 20, Math.PI); // far end, looking back south
  await page.waitForTimeout(500);
  await shot('12b-corridor-signs-back');
  await teleport(0.2, aisleZ + 1.95, -Math.PI / 2);
  await page.waitForTimeout(500);
  await shot('13-door-panel');

  // N in the world: teleport to the next open failure (after the last one visited)
  const next = () => page.evaluate(() => window.__facility.next);
  const shown = () => page.evaluate(() => window.__facility.shown);
  const t0 = await next();
  check(route.includes(t0), `N target is a failure of the route (${t0})`);
  await page.keyboard.press('KeyN');
  check(await until(async () => {
    const p = await page.evaluate((id) => window.__facility.level.locate(id), t0);
    const i = await info();
    return i.state === 'playing' && Math.hypot(i.x - p.x, i.z - p.z) < 0.05;
  }, T(20000)), 'N flies to the next open failure');
  check(await waitPrompt('Open diagnostics'), 'standing at the failure station after N');
  await page.keyboard.press('KeyE');
  await page.waitForTimeout(400);
  const title1 = await page.locator('.diag-title h2').innerText();
  await page.keyboard.press('KeyI');
  await page.waitForTimeout(200);
  check((await shown()) === t0 && (await tri(t0)) === 'INVESTIGATED', 'I marks the failure as investigated');
  check(await page.locator('.seg button.active[data-triage="INVESTIGATED"]').isVisible(), 'triage control shows "investigated"');
  check((await page.locator('.diag-title .badge').innerText()) === 'FAILED', 'test result stays FAILED');
  // Cause note: C focuses the field, typing does not trigger shortcuts (E, N, I, R …)
  const NOTE = 'Root cause: PSP sandbox returned 503 – retry not implemented (JIRA SHOP-1234)';
  await page.keyboard.press('KeyC');
  await page.waitForTimeout(200);
  await page.keyboard.type(NOTE);
  await page.waitForTimeout(200);
  const note = (id) => page.evaluate(([run, id]) => window.__facility.triage.comment(run, id), [RUN88, id]);
  check((await note(t0)) === NOTE && (await info()).state === 'diagnostics', 'C + typing stores the cause note (no shortcut fired)');
  await shot('14-triage-diagnostics');
  await page.keyboard.press('Escape');
  await page.waitForTimeout(200);
  check((await info()).state === 'diagnostics', 'first Esc only leaves the note field');
  // N inside diagnostics: next failure directly
  const travels0 = await page.evaluate(() => window.__facility.travels);
  await page.keyboard.press('KeyN');
  // Details close, the camera flies to the next station, details open again
  check(await page.evaluate((n) => window.__facility.travels > n, travels0), 'N in diagnostics starts the camera fly-over');
  await shot('14b-fly-over');
  await until((i) => i.state === 'diagnostics', T(20000));
  await page.waitForTimeout(200);
  const title2 = await page.locator('.diag-title h2').innerText();
  const t1 = await shown();
  check((await page.locator('.diag-comment textarea').inputValue()) === '', 'note field is empty for the next failure');
  check((await info()).state === 'diagnostics' && title2 !== title1, 'N in diagnostics shows the next failure');
  check((await page.locator('.seg button[data-triage="RESOLVED"]').count()) === 0, 'no "resolved" state (a failure is never fixed in its own run)');
  await page.click('.seg button[data-triage="INVESTIGATED"]');
  await page.waitForTimeout(200);
  check((await tri(t1)) === 'INVESTIGATED', 'button marks the next failure as investigated');
  await page.keyboard.press('KeyE');
  await until((i) => i.state !== 'diagnostics', T(3000));
  if ((await info()).state !== 'playing') {
    await page.mouse.click(CX, CY);
    await until((i) => i.state === 'playing', T(10000));
  }
  check((await page.locator('[data-triage]').first().innerText()).includes('2/22'), 'HUD shows triage 2/22');
  await page.waitForTimeout(300);
  await shot('15-station-triaged');

  // Map: open, Enter goes to the next open failure, Esc closes
  await page.keyboard.press('KeyM');
  await page.waitForTimeout(400);
  check((await info()).state === 'map' && (await page.locator('.mapov').isVisible()), 'M opens the map');
  await shot('16-map');
  const t2 = await next();
  check(![t0, t1].includes(t2), 'next target skips triaged failures');
  await page.keyboard.press('Enter');
  check(await until(async () => {
    const p = await page.evaluate((id) => window.__facility.level.locate(id), t2);
    const i = await info();
    return i.state === 'playing' && Math.hypot(i.x - p.x, i.z - p.z) < 0.05;
  }, T(20000)), 'Enter on the map goes to the next open failure (skips triaged ones)');
  await page.keyboard.press('KeyM');
  await page.waitForTimeout(300);
  await page.keyboard.press('Escape');
  check(await until((i) => i.state === 'playing' || i.state === 'menu', T(3000)), 'Esc closes the map');
  if ((await info()).state !== 'playing') {
    await page.mouse.click(CX, CY);
    await until((i) => i.state === 'playing', T(10000));
  }

  // H: back to the hub
  await page.keyboard.press('KeyH');
  check(await until((i) => i.state === 'playing' && i.area === 'Central Hub', T(20000)), 'H returns to the hub');

  // Result list shows triage, "open" filter
  await goTo('run-index');
  await waitPrompt('Open run index');
  await page.keyboard.press('KeyE');
  await page.waitForTimeout(400);
  check((await page.locator('.testlist .testlist-note').count()) === 1, 'list shows the cause note');
  check((await page.locator('.testlist .tri-investigated').count()) === 2, 'list shows triage states');
  await page.click('.runsel-chips [data-filter="OPEN"]');
  await page.waitForTimeout(200);
  check((await page.locator('.testlist .runsel-row').count()) === 20, '"open" filter shows the 20 untriaged failures');
  await page.keyboard.press('Escape');

  // Persistence across reloads
  await page.reload();
  await until((i) => i.state === 'menu');
  check((await note(t0)) === NOTE, 'cause note survives a page reload');
  check((await tri(t0)) === 'INVESTIGATED' && (await tri(t1)) === 'INVESTIGATED', 'triage survives a page reload');

  // ---------------------------------------------------------- iteration 5: UX review fixes
  await page.mouse.click(CX, CY);
  await until((i) => i.state === 'playing', T(10000));
  await page.evaluate((id) => window.__facility.enterRun(id), RUN88);
  check(await until((i) => i.state === 'playing' && i.level?.startsWith('#88 ')), 'back in run #88');
  check(await page.waitForFunction(() => {
    const t = document.querySelector('.hud-toast');
    return t && !t.hidden && t.textContent.includes('distinct errors');
  }, null, { timeout: T(5000) }).then(() => true, () => false), 'entering a run shows the N / M onboarding hint');

  // Same error: TC-1008 shares "status code <200> but was <500>" with 4 other failures
  await goTo('TC-1008');
  await waitPrompt('Open diagnostics');
  await page.keyboard.press('KeyE');
  await page.waitForTimeout(400);
  check((await page.locator('.diag-context .sim').count()) === 4, 'diagnostics lists the 4 other failures with the same error');
  check((await page.locator('.diag-context').innerText()).includes('of 22'), 'diagnostics shows the position in the route');
  const CAUSE = 'Payment API returns 500 since PSP client upgrade (SHOP-1301)';
  await page.keyboard.press('KeyC');
  await page.waitForTimeout(150);
  await page.keyboard.type(CAUSE);
  await page.keyboard.press('Escape');
  await page.waitForTimeout(200);
  check(await page.locator('.diag-apply').isEnabled(), '"mark all" is enabled once there is a note');
  await shot('17-same-error');
  await page.click('.diag-apply');
  await page.waitForTimeout(300);
  const cluster = ['TC-1008', 'TC-1137', 'TC-1143', 'TC-1144', 'TC-1176'];
  const applied = await page.evaluate(([run, ids]) => ids.map((id) => [window.__facility.triage.get(run, id), window.__facility.triage.comment(run, id)]), [RUN88, cluster]);
  check(applied.every(([st, c]) => st === 'INVESTIGATED' && c === CAUSE), 'state + note applied to all 5 failures with the same error');
  // Shift+I: mark investigated and go to the next open failure in one key
  const before = await shown();
  await page.keyboard.press('Shift+KeyI');
  await until((i) => i.state === 'travel', T(2000));
  await until((i) => i.state === 'diagnostics', T(20000));
  await page.waitForTimeout(200);
  check((await tri(before)) === 'INVESTIGATED' && (await shown()) !== before && (await info()).state === 'diagnostics', 'Shift+I marks investigated and shows the next open failure');
  const nextShown = await shown();
  check(!cluster.includes(nextShown) && (await tri(nextShown)) === 'NOT_INVESTIGATED', 'next failure is an open one (cluster skipped)');
  // Mouse: "next open failure" button (regression: clicks in the triage bar were swallowed)
  await page.click('.diag-next[data-next]');
  await until((i) => i.state === 'travel', T(2000));
  await page.keyboard.press('KeyN'); // N during the fly-over skips it
  check(await until((i) => i.state === 'diagnostics', T(4000)), 'N during the fly-over skips to the target');
  await page.waitForTimeout(200);
  check((await shown()) !== nextShown, 'clicking "next open failure" works');
  await page.keyboard.press('KeyE');
  await until((i) => i.state !== 'diagnostics', T(3000));

  // Report
  const report = await page.evaluate(() => window.__facility.report());
  check(report.includes('### 5× 1 expectation failed.') && report.includes(CAUSE) && /22 failures · 14 distinct errors/.test(report), 'triage report groups by error and contains the notes');
  if ((await info()).state !== 'playing') {
    await page.mouse.click(CX, CY);
    await until((i) => i.state === 'playing', T(10000));
  }
  await goTo('run-index');
  await waitPrompt('Open run index');
  await page.keyboard.press('KeyE');
  await page.waitForTimeout(400);
  check((await page.locator('.testlist .same-badge').count()) >= 5, 'list marks failures that share an error (×n)');
  await page.click('[data-report]');
  await page.waitForTimeout(400);
  const clip = await page.evaluate(() => navigator.clipboard.readText()).catch(() => '');
  check(clip.startsWith('## Triage #88'), 'run index button copies the report to the clipboard');
  await shot('18-list-report');
  await page.keyboard.press('Escape');

  // ---- Triage shared through JTM (?jtm=…): fake JTM endpoints, fresh browser profile
  // The first page is done: close it, its WebGL loop would halve the CPU of the
  // software renderer and make the fly-overs below time out.
  await page.close();
  {
    const run88 = JSON.parse(readFileSync(new URL('../public/data/runs/shop-platform-nightly-full-88.json', import.meta.url), 'utf8'));
    const jtm = new Map(run88.results.filter((r) => r.status === 'FAILED' || r.status === 'BLOCKED')
      .map((r) => [r.testCaseId, { testCaseId: r.testCaseId, status: r.status, triageState: 'NOT_INVESTIGATED', triageNote: null, triageBy: null, triageAt: null }]));
    const posts = [];
    let down = false;
    const ctx = await browser.newContext({ viewport: { width: VW, height: VH } });
    const p2 = await ctx.newPage();
    p2.on('pageerror', (e) => pageErrors.push(`[jtm] ${e}`));
    await p2.route('**/jenkins/crumbIssuer/api/json', (r) => r.fulfill({ json: { crumbRequestField: 'Jenkins-Crumb', crumb: 'c1' } }));
    await p2.route('**/jenkins/jtm/runs/*/triage', (r) =>
      down ? r.abort('internetdisconnected') : r.fulfill({ json: { runId: RUN88, results: [...jtm.values()] } }));
    await p2.route('**/jenkins/jtm/runs/*/setTriage', (r) => {
      if (down) return r.abort('internetdisconnected');
      const b = new URLSearchParams(r.request().postData());
      posts.push({ url: r.request().url(), crumb: r.request().headers()['jenkins-crumb'], ...Object.fromEntries(b) });
      const row = jtm.get(b.get('testCaseId'));
      if (!row) return r.fulfill({ status: 404, body: 'no such result' });
      if (b.has('triageState')) row.triageState = b.get('triageState');
      if (b.has('triageNote')) row.triageNote = b.get('triageNote').trim() ? b.get('triageNote') : null;
      Object.assign(row, { triageBy: 'smoke', triageAt: new Date().toISOString() });
      return r.fulfill({ json: { ok: true, ...row } });
    });
    const [alice] = [...jtm.keys()];
    Object.assign(jtm.get(alice), { triageState: 'RESOLVED', triageNote: 'fixed by alice', triageBy: 'alice', triageAt: '2026-12-06T09:00:00Z' });

    const f = (fn, arg) => p2.evaluate(fn, arg);
    const syncText = () => p2.locator('[data-sync]').textContent().catch(() => '');
    const waitSync = async (re, ms = T(15000)) => {
      const t0 = Date.now();
      while (Date.now() - t0 < ms) {
        if (re.test(await syncText())) return true;
        await p2.waitForTimeout(150);
      }
      return false;
    };
    await p2.goto(url + '?jtm=/jenkins/jtm&data=sample'); // fake JTM serves the analysis only
    await p2.waitForFunction(() => window.__facility?.state === 'menu', null, { timeout: T(20000) });
    await p2.mouse.click(CX, CY);
    await p2.waitForFunction(() => window.__facility.state === 'playing', null, { timeout: T(20000) });
    await f((id) => window.__facility.enterRun(id), RUN88);
    await p2.waitForFunction(() => window.__facility.state === 'playing' && window.__facility.level?.title.startsWith('#88 '), null, { timeout: T(20000) });
    check(await waitSync(/synced/), 'JTM: HUD shows the triage is synced');
    check(await f(([r, id]) => window.__facility.triage.comment(r, id) === 'fixed by alice' && window.__facility.triage.get(r, id) === 'INVESTIGATED', [RUN88, alice]),
      'JTM: analysis of another user is shown (state + note)');

    const markNext = async () => {
      const id = await f(() => window.__facility.next);
      await p2.keyboard.press('KeyN');
      await p2.waitForFunction(() => window.__facility.state === 'playing', null, { timeout: T(20000) }).catch(async (e) => {
        console.log('  state after N:', JSON.stringify(await f(() => ({ s: window.__facility.state, lock: !!document.pointerLockElement, focus: document.hasFocus() }))));
        throw e;
      });
      // I acts on the station in the crosshair: wait until it is targeted
      await p2.waitForFunction((id) => {
        const f = window.__facility;
        const p = f.level.locate(id);
        const el = document.querySelector('.hud-prompt');
        return f.state === 'playing' && Math.hypot(f.player.x - p.x, f.player.z - p.z) < 0.05 &&
          el && !el.hidden && el.textContent.includes('Open diagnostics');
      }, id, { timeout: T(20000) });
      await p2.keyboard.press('KeyI');
      await p2.waitForTimeout(150);
      return id;
    };
    const mine = await markNext();
    check(mine !== alice, 'JTM: N skips the failure analysed by someone else');
    check(await waitSync(/synced/) && jtm.get(mine).triageState === 'INVESTIGATED', 'JTM: I is saved to JTM');
    check(posts.at(-1)?.crumb === 'c1' && posts.at(-1).url.includes(`/jenkins/jtm/runs/${RUN88}/setTriage`), 'JTM: POST carries the crumb');

    down = true;
    const offline = await markNext();
    check(await waitSync(/offline · 1 pending/), 'JTM: offline change stays pending');
    await snap(p2, '19-jtm-offline');
    down = false;
    check(await waitSync(/synced/, T(20000)) && jtm.get(offline).triageState === 'INVESTIGATED', 'JTM: pending change is sent after reconnecting');

    Object.assign(jtm.get(offline), { triageState: 'RESOLVED', triageNote: 'dup of SHOP-1', triageBy: 'bob' });
    await f((id) => window.__facility.sync.pull(id), RUN88);
    check(await f(([r, id]) => window.__facility.triage.get(r, id) === 'INVESTIGATED', [RUN88, offline]), 'JTM: change by another user arrives on pull (old RESOLVED → investigated)');
    check((await p2.locator('.hud-toast').textContent()).includes('by bob'), 'JTM: toast names who changed it');
    check(jtm.get(offline).triageNote === 'dup of SHOP-1' && posts.every((x) => x.testCaseId !== alice), 'JTM: remote changes are not echoed back');
    await ctx.close();
  }

  // --- Touch-only device (phone): no world, a hint and a way back instead ---------
  {
    console.log('— touch-only device');
    const ctx = await browser.newContext({ viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true });
    const p3 = await ctx.newPage();
    p3.on('pageerror', (e) => pageErrors.push(String(e)));
    // The way back leads to JTM: answer it here instead of the dev proxy to a Jenkins
    await p3.route('**/jenkins/jtm/runs/**', (r) => r.fulfill({ contentType: 'text/html', body: '<title>JTM</title>' }));
    await p3.goto(url + '?jtm=/jenkins/jtm&run=r1');
    await p3.waitForFunction(() => document.querySelector('.screen [data-title]')?.textContent === 'Not available on this device', null, { timeout: T(20000) })
      .then(() => check(true, 'touch-only: "Not available on this device" instead of the facility'),
        () => check(false, 'touch-only: "Not available on this device" instead of the facility'));
    await p3.waitForTimeout(1500); // the archive would be loaded and shown by now
    check(await p3.evaluate(() => !window.__facility.level && document.querySelector('.screen [data-title]').textContent === 'Not available on this device'),
      'touch-only: the facility does not start');
    check((await p3.locator('.screen [data-primary]').textContent()) === 'Back to the run in JTM' && (await p3.locator('.screen [data-keys]').isHidden()),
      'touch-only: offers the way back to the run, no key help');
    await p3.locator('.screen [data-primary]').click();
    await p3.waitForURL('**/jenkins/jtm/runs/r1/', { timeout: T(10000) }).then(() => check(true, 'touch-only: button leads back to the run in JTM'),
      () => check(false, `touch-only: button leads back to the run in JTM (at ${p3.url()})`));

    await p3.goto(url + '?data=sample&touch=force');
    await p3.waitForFunction(() => document.querySelector('.screen [data-title]')?.textContent === 'Test Facility' && !!window.__facility.level, null, { timeout: T(20000) })
      .then(() => check(true, 'touch-only: ?touch=force starts it anyway'), () => check(false, 'touch-only: ?touch=force starts it anyway'));
    await ctx.close();
  }

  check(pageErrors.length === 0, `no page errors${pageErrors.length ? ': ' + pageErrors.join(' | ') : ''}`);
} catch (err) {
  console.error(err);
  failures++;
} finally {
  await browser.close();
  await new Promise((r) => server.httpServer.close(r));
}

console.log(failures ? `\n${failures} check(s) failed` : '\nsmoke test passed');
process.exit(failures ? 1 : 0);
