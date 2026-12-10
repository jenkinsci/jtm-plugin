// Records the README pictures of the 3D test facility (experimental) from a Jenkins with
// JTM: stills in docs/images/facility3d-*.png and the GIF docs/images/facility3d-demo.gif.
//
// Prepare the Jenkins once: switch on Manage Jenkins → System → "JTM – experimental
// features" → 3D test facility, and copy the large sample run into JTM (with output,
// logs and screenshots):
//   cd prototypes/3d-facility
//   JTM_JENKINS=http://jenkins.example:8080 JTM_AUTH=me:<api token> npm run seed-jtm
//
// Then, from e2e/:
//   JENKINS_BASE_URL=http://jenkins.example:8080 JENKINS_USER=me JENKINS_TOKEN=<api token> \
//     npm run demo:record-3d
//
// The script resets the analysis of the sample run before recording and leaves one
// failure analysed. Renders on the GPU (headless Chromium with ANGLE/EGL, ~60 fps); with
// JTM_3D_SOFTWARE=1 on SwiftShader instead (no GPU needed, but ~20 fps and choppy frames).
// Optional: JTM_3D_RUN (default shop-platform-nightly-full-88), JTM_3D_GIF_WIDTH (640),
// JTM_3D_GIF_FPS (10), JTM_3D_GIF_COLORS (128).

import { writeFileSync } from 'fs';
import { dirname, join } from 'path';
import { fileURLToPath } from 'url';
import { chromium } from '@playwright/test';
import gifenc from 'gifenc';
import { PNG } from 'pngjs';

const { GIFEncoder, quantize, applyPalette } = gifenc;

const here = dirname(fileURLToPath(import.meta.url));
const images = join(here, '..', '..', 'docs', 'images');
const base = (process.env.JENKINS_BASE_URL || '').replace(/\/$/, '');
const user = process.env.JENKINS_USER || '';
const token = process.env.JENKINS_TOKEN || process.env.JENKINS_PASSWORD || '';
const runId = process.env.JTM_3D_RUN || 'shop-platform-nightly-full-88';
const gifWidth = Number(process.env.JTM_3D_GIF_WIDTH || 640);
const gifFps = Number(process.env.JTM_3D_GIF_FPS || 10);
const gifColors = Number(process.env.JTM_3D_GIF_COLORS || 128);
const NOTE = 'Guest checkout times out at "Place order" – PSP sandbox, see https://jira.example.com/browse/SHOP-482';

if (!base || !user || !token) {
  console.error('Set JENKINS_BASE_URL, JENKINS_USER and JENKINS_TOKEN (Jenkins API token).');
  process.exit(1);
}
const auth = 'Basic ' + Buffer.from(`${user}:${token}`).toString('base64');

const browser = await chromium.launch({
  channel: 'chromium', // new headless mode: GPU and screencast frames
  args: process.env.JTM_3D_SOFTWARE
    ? ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader']
    : ['--use-angle=gl-egl', '--enable-gpu', '--ignore-gpu-blocklist'],
});
const context = await browser.newContext({
  viewport: { width: 1280, height: 720 },
  deviceScaleFactor: 1,
  extraHTTPHeaders: { Authorization: auth },
});
const page = await context.newPage();
page.on('pageerror', (e) => console.error('page error:', String(e)));

const facility = (fn, arg) => page.evaluate(fn, arg);
const state = () => facility(() => window.__facility.state);
async function until(pred, ms = 30000) {
  const t0 = Date.now();
  while (Date.now() - t0 < ms) {
    if (await pred()) return;
    await page.waitForTimeout(100);
  }
  throw new Error('timed out waiting: ' + pred.toString());
}
async function still(name) {
  await page.screenshot({ path: join(images, `facility3d-${name}.png`) });
  console.log(`✓ docs/images/facility3d-${name}.png`);
}

// ---------------------------------------------------------------- analysis reset

async function resetAnalysis() {
  const crumbRes = await page.request.get(`${base}/crumbIssuer/api/json`);
  const crumb = crumbRes.ok() ? await crumbRes.json() : null;
  const headers = crumb ? { [crumb.crumbRequestField]: crumb.crumb } : {};
  const run = await (await page.request.get(`${base}/jtm/runs/${runId}/json`)).json();
  const failures = run.results.filter((r) => r.status === 'FAILED' || r.status === 'BLOCKED');
  for (const r of failures) {
    await page.request.post(`${base}/jtm/runs/${runId}/setTriage`, {
      headers,
      form: { testCaseId: r.testCaseId, triageState: 'NOT_INVESTIGATED', triageNote: '' },
    });
  }
  console.log(`✓ analysis of ${failures.length} failures reset`);
  return run;
}

// ---------------------------------------------------------------- frames → GIF

const frames = [];
/** Screencast: Chromium sends a frame whenever the page changes (static scenes: none). */
async function startRecording() {
  const cdp = await context.newCDPSession(page);
  cdp.on('Page.screencastFrame', async (f) => {
    frames.push({ t: f.metadata.timestamp * 1000, png: Buffer.from(f.data, 'base64') });
    await cdp.send('Page.screencastFrameAck', { sessionId: f.sessionId }).catch(() => {});
  });
  await cdp.send('Page.startScreencast', { format: 'png' });
  return async () => {
    await cdp.send('Page.stopScreencast');
    frames.push({ t: Date.now(), png: frames[frames.length - 1].png }); // the end of the last scene
  };
}

function resize(src, sw, sh, dw, dh) {
  const dst = new Uint8ClampedArray(dw * dh * 4);
  const sx = sw / dw;
  const sy = sh / dh;
  for (let y = 0; y < dh; y++) {
    for (let x = 0; x < dw; x++) {
      let r = 0, g = 0, b = 0, n = 0;
      for (let yy = Math.floor(y * sy); yy < Math.min(sh, Math.ceil((y + 1) * sy)); yy++) {
        for (let xx = Math.floor(x * sx); xx < Math.min(sw, Math.ceil((x + 1) * sx)); xx++) {
          const i = (yy * sw + xx) * 4;
          r += src[i]; g += src[i + 1]; b += src[i + 2]; n++;
        }
      }
      const o = (y * dw + x) * 4;
      dst[o] = r / n; dst[o + 1] = g / n; dst[o + 2] = b / n; dst[o + 3] = 255;
    }
  }
  return dst;
}

function writeGif() {
  // Every frame that starts a new 1/fps slot; its delay lasts until the next kept frame.
  const kept = [];
  for (const f of frames) {
    if (!kept.length || f.t - kept[kept.length - 1].t >= 1000 / gifFps) kept.push(f);
  }
  // Pixels that did not change (much) since the shown frame stay transparent, so the
  // previous frame shows through: long runs of one index compress to almost nothing.
  const gif = GIFEncoder();
  let w = 0, h = 0;
  let shown = null;
  for (let i = 0; i < kept.length - 1; i++) {
    const png = PNG.sync.read(kept[i].png);
    w = gifWidth;
    h = Math.round((png.height * w) / png.width);
    const rgba = resize(png.data, png.width, png.height, w, h);
    const delay = Math.round(kept[i + 1].t - kept[i].t) + (i === kept.length - 2 ? 2000 : 0);
    if (!shown) {
      const palette = quantize(rgba, gifColors);
      gif.writeFrame(applyPalette(rgba, palette), w, h, { palette, delay });
      shown = rgba;
      continue;
    }
    const changed = new Uint8Array(w * h);
    for (let p = 0; p < w * h; p++) {
      const o = p * 4;
      const d = Math.abs(rgba[o] - shown[o]) + Math.abs(rgba[o + 1] - shown[o + 1]) + Math.abs(rgba[o + 2] - shown[o + 2]);
      if (d > 30) { // the sum over r, g and b; dark scenes hide small steps
        changed[p] = 1;
        shown[o] = rgba[o]; shown[o + 1] = rgba[o + 1]; shown[o + 2] = rgba[o + 2];
      }
    }
    const palette = quantize(rgba, gifColors - 1);
    const transparentIndex = palette.length;
    palette.push([0, 0, 0]);
    const index = applyPalette(rgba, palette.slice(0, transparentIndex));
    for (let p = 0; p < w * h; p++) if (!changed[p]) index[p] = transparentIndex;
    gif.writeFrame(index, w, h, { palette, delay, transparent: true, transparentIndex, dispose: 1 });
  }
  gif.finish();
  const out = join(images, 'facility3d-demo.gif');
  writeFileSync(out, gif.bytes());
  console.log(`✓ docs/images/facility3d-demo.gif (${kept.length - 1} frames, ${w}x${h}, ${(gif.bytes().length / 1e6).toFixed(1)} MB)`);
}

/** Back to walking after an overlay: the pointer lock may need a click. */
async function resume() {
  await page.waitForTimeout(300);
  if ((await state()) !== 'playing') {
    await page.mouse.click(640, 360);
    await until(async () => (await state()) === 'playing');
  }
}

/**
 * Autopilot: walks the player along `pts` like a person would – constant pace, turning
 * smoothly into each corner (slower while turning), finally turning to `yaw`. Doors open
 * on their own as the player comes near.
 */
async function walk(pts, { speed = 3.4, yaw } = {}) {
  await facility(([pts, speed, endYaw]) => new Promise((resolve) => {
    const pl = window.__facility.player;
    const wrap = (a) => Math.atan2(Math.sin(a), Math.cos(a));
    const TURN = 2.4; // rad/s
    let i = 0;
    let last = performance.now();
    function step(now) {
      const dt = Math.min(0.05, (now - last) / 1000);
      last = now;
      const x = pl.x, z = pl.z;
      let heading = pl.heading;
      while (i < pts.length && Math.hypot(pts[i].x - x, pts[i].z - z) < 0.05) i++;
      if (i >= pts.length) {
        const diff = endYaw == null ? 0 : wrap(endYaw - heading);
        if (Math.abs(diff) < 0.01) return resolve();
        pl.teleport(x, z, heading + Math.sign(diff) * Math.min(Math.abs(diff), TURN * dt));
        return requestAnimationFrame(step);
      }
      const t = pts[i];
      const dx = t.x - x, dz = t.z - z;
      const d = Math.hypot(dx, dz);
      // Look along the path; shortly before a corner already into the next leg
      let lx = dx / d, lz = dz / d;
      const next = pts[i + 1];
      if (next && d < 1.6) {
        const k = 1 - d / 1.6;
        const nx = next.x - t.x, nz = next.z - t.z, nd = Math.hypot(nx, nz) || 1;
        lx = lx * (1 - k) + (nx / nd) * k;
        lz = lz * (1 - k) + (nz / nd) * k;
      }
      const diff = wrap(Math.atan2(-lx, -lz) - heading);
      heading += Math.sign(diff) * Math.min(Math.abs(diff), TURN * dt);
      const pace = Math.max(0.3, Math.cos(Math.min(Math.abs(diff), Math.PI / 2)));
      const s = Math.min(d, speed * pace * dt);
      pl.teleport(x + (dx / d) * s, z + (dz / d) * s, heading);
      requestAnimationFrame(step);
    }
    requestAnimationFrame(step);
  }), [pts, speed, yaw ?? null]);
}

/** Turns on the spot by `delta` radians (looking around). */
async function look(delta) {
  const yaw = await facility(() => window.__facility.player.heading);
  await walk([], { yaw: yaw + delta });
}

/** Clicks into the page until the pointer lock takes (the menu may not listen yet). */
async function play() {
  for (let i = 0; i < 10 && (await state()) !== 'playing'; i++) {
    await page.mouse.click(640, 360);
    await page.waitForTimeout(1000);
  }
  await until(async () => (await state()) === 'playing', 3000);
}

// ---------------------------------------------------------------- scenes

try {
  const run = await resetAnalysis();
  const e2e = run.results.find((r) => r.status === 'FAILED' && /guestCheckout/i.test(r.title || r.name || ''))
    ?? run.results.find((r) => r.status === 'FAILED' && (r.attachments || []).some((a) => a.type === 'image'));
  if (!e2e) throw new Error('no failure with a screenshot in ' + runId + ' (seed it with npm run seed-jtm)');

  // ---- run archive: the gates of the newest runs
  await page.goto(`${base}/jtm/3d/`);
  await until(async () => (await facility(() => window.__facility?.level && window.__facility.state)) === 'menu', 60000);
  await page.waitForTimeout(1500);
  await play();
  const gate = await facility(async (id) => {
    const runs = await window.__facility.source.listRuns();
    return runs.slice(0, 5).findIndex((r) => r.id === id);
  }, runId);
  if (gate < 0) throw new Error(runId + ' is not one of the 5 newest runs, so it has no gate in the archive');
  const gateX = [-8, -4, 0, 4, 8][gate];
  await facility(() => window.__facility.player.teleport(0, 4, 0));
  await page.waitForTimeout(1500);
  await still('archive');

  // ---- GIF: archive → gate → hub → door → corridor → sector → terminal → diagnostics →
  //      note with ticket link → camera flight to the next failure → map
  await facility(() => window.__facility.player.teleport(0, 5.5, 0));
  await page.waitForTimeout(500);
  const stop = await startRecording();
  await page.waitForTimeout(700);
  await walk([{ x: gateX * 0.55, z: 0.5 }, { x: gateX, z: -2.8 }, { x: gateX, z: -6.4 }], { speed: 3.6 });
  await until(async () => (await facility(() => window.__facility.level?.title)) !== 'Run Archive', 30000);
  await until(async () => ['playing', 'menu'].includes(await state()), 30000);
  if ((await state()) === 'menu') await play();
  await page.waitForTimeout(1200);
  await look(0.7);
  await look(-1.4);
  await look(0.7);
  const target = await facility((id) => window.__facility.level.locate(id), e2e.testCaseId);
  const path = await facility((to) => {
    const f = window.__facility;
    return f.level.pathTo({ x: f.player.x, z: f.player.z }, to);
  }, target);
  console.log('path:', path.map((p) => `(${p.x.toFixed(1)}, ${p.z.toFixed(1)})`).join(' → '));
  await walk(path.slice(1), { speed: 3.6, yaw: target.yaw });
  await page.waitForTimeout(900);
  await page.keyboard.press('KeyE');
  await until(async () => (await state()) === 'diagnostics');
  if ((await facility(() => window.__facility.shown)) !== e2e.testCaseId) {
    throw new Error('diagnostics shows ' + (await facility(() => window.__facility.shown)) + ', not ' + e2e.testCaseId);
  }
  await page.waitForTimeout(1800);
  await page.click('.diag-comment textarea');
  await page.keyboard.type(NOTE, { delay: 18 });
  await page.waitForTimeout(1000);
  // the note alone marks the failure investigated (I would toggle it back)
  await page.locator('.diag-comment textarea').blur();
  await page.waitForTimeout(1200);
  await still('diagnostics');
  await page.keyboard.press('KeyE');
  await resume();
  await page.waitForTimeout(600);
  await page.keyboard.press('KeyN');
  await until(async () => (await state()) === 'travel', 5000).catch(() => {});
  await until(async () => (await state()) !== 'travel', 15000);
  await resume();
  await page.waitForTimeout(1500);
  await page.keyboard.press('KeyM');
  await until(async () => (await state()) === 'map');
  await page.waitForTimeout(2500);
  await stop();
  writeGif();
  await still('map');
  await page.keyboard.press('KeyM');
  await resume();

  // ---- still: the hub where every run starts
  await facility(() => window.__facility.player.teleport(0, 3.5, 0));
  await page.waitForTimeout(1500);
  await still('hub');

  // ---- run view in JTM: the analysis written in 3D, with its link chip, and the details
  await page.setViewportSize({ width: 1600, height: 1400 });
  await page.goto(`${base}/jtm/runs/${runId}/`);
  const row = (id) => page.locator('table.jtm-run-results-table tbody tr').filter({
    has: page.locator(`form.jtm-triage[data-test-case-id="${id}"]`),
  });
  const shotRow = row(e2e.testCaseId);
  await shotRow.locator('details.jtm-result-details summary').click();
  await page.waitForFunction(() => [...document.querySelectorAll('.jtm-result-shots img')].every((i) => i.complete));
  const header = page.locator('table.jtm-run-results-table thead');
  await header.evaluate((el) => window.scrollBy(0, el.getBoundingClientRect().top - 110));
  await page.waitForTimeout(300);
  const top = (await header.boundingBox()).y;
  const last = await shotRow.boundingBox();
  const table = await page.locator('table.jtm-run-results-table').boundingBox();
  await page.screenshot({
    path: join(images, 'run-detail-analysis.png'),
    clip: { x: table.x - 8, y: top - 8, width: table.width + 16, height: last.y + last.height - top + 16 },
  });
  console.log('✓ docs/images/run-detail-analysis.png');
} finally {
  await browser.close();
}
