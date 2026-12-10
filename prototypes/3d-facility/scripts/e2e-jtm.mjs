/**
 * Real end-to-end check of the team triage: facility <-> JTM run view.
 * Needs a JTM with the triage endpoints (`./mvnw hpi:run`), the seeded run
 * (`npm run seed-jtm`) and the facility dev server with the /jenkins proxy:
 *
 *   JTM_JENKINS=http://localhost:8099/jenkins npm run dev -- --port 5174
 *   JTM_JENKINS=http://localhost:8099/jenkins npm run e2e-jtm -- http://localhost:5174
 *
 * JTM_JENKINS is the Jenkins URL incl. context path; with a Jenkins that needs
 * a login also set JTM_AUTH=user:apiToken (for the dev server and this script).
 *
 * Against the page the plugin serves (experimental switch on, no dev server):
 *
 *   JTM_JENKINS=http://host:8091 JTM_AUTH=admin:admin npm run e2e-jtm -- plugin
 *
 * Changes the triage of the first open failure of run #88 in JTM.
 */
import { mkdirSync } from 'node:fs';
import { chromium } from 'playwright';
const FAC = process.argv[2] ?? 'http://localhost:5173';
const PLUGIN = FAC === 'plugin';
const RUN = 'shop-platform-nightly-full-88';
const JRUN = `${(process.env.JTM_JENKINS ?? 'http://localhost:8080/jenkins').replace(/\/+$/, '')}/jtm/runs/${RUN}/`;
const auth = process.env.JTM_AUTH && { Authorization: `Basic ${Buffer.from(process.env.JTM_AUTH).toString('base64')}` };
const shots = process.env.SMOKE_SHOTS;
if (shots) mkdirSync(shots, { recursive: true });
let fails = 0;
const check = (ok, m) => { console.log(`${ok ? '✓' : '✗'} ${m}`); if (!ok) fails++; };
const b = await chromium.launch({ args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
const ctx = await b.newContext({ viewport: { width: 1440, height: 900 } });
const fac = await ctx.newPage();
fac.on('pageerror', (e) => console.log('pageerror', String(e)));
if (PLUGIN) {
  // Served by Jenkins: same origin, the run comes from the URL
  if (auth) await fac.setExtraHTTPHeaders(auth);
  const res = await fac.goto(`${JRUN}3d/`);
  check(res.status() === 200, `plugin serves ${JRUN}3d/ (switch on)`);
  await fac.waitForFunction(() => window.__facility?.level?.title.startsWith('#88 '), null, { timeout: 60000 });
  check(true, 'plugin page starts in run #88');
  await fac.waitForFunction(() => window.__facility.state === 'menu', null, { timeout: 30000 });
  check(await fac.getByText('Open run in JTM').count() === 1, 'pause screen offers "Open run in JTM"');
  await fac.mouse.click(720, 300);
} else {
  await fac.goto(`${FAC}/?jtm=/jenkins/jtm`);
  await fac.waitForFunction(() => window.__facility?.state === 'menu', null, { timeout: 60000 });
  await fac.mouse.click(720, 450);
  await fac.waitForFunction(() => window.__facility.state === 'playing', null, { timeout: 30000 });
  await fac.evaluate((id) => window.__facility.enterRun(id), RUN);
  await fac.waitForFunction(() => window.__facility.level?.title.startsWith('#88 '), null, { timeout: 30000 });
}
const syncText = () => fac.locator('[data-sync]').textContent();
await fac.waitForFunction(() => document.querySelector('[data-sync]')?.textContent.includes('synced'), null, { timeout: 20000 });
check(true, 'facility synced with real JTM');
const id = await fac.evaluate(() => window.__facility.next);
await fac.evaluate(([r, id]) => { window.__facility.triage.set(r, id, 'INVESTIGATED'); window.__facility.triage.setComment(r, id, 'PSP sandbox down (SHOP-1234)'); }, [RUN, id]);
await fac.evaluate(() => window.__facility.sync.flush());
check((await syncText()).includes('synced'), `3D change sent (${id})`);

const jp = await ctx.newPage();
// The run view is opened directly at Jenkins (not through the proxy). Jenkins
// redirects to its login page instead of a 401 challenge, so send the login
// with every request of this page.
if (auth) await jp.setExtraHTTPHeaders(auth);
await jp.goto(JRUN);
const form = jp.locator(`form.jtm-triage[data-test-case-id="${id}"]`);
check(await form.count() === 1, 'JTM run view has an analysis form for the failure');
check(await form.locator('select').inputValue() === 'INVESTIGATED', 'JTM run view shows the state set in 3D');
check(await form.locator('textarea').inputValue() === 'PSP sandbox down (SHOP-1234)', 'JTM run view shows the note written in 3D');
check(Number(await jp.locator('[data-jtm-triaged]').first().textContent()) >= 1, 'JTM summary counts the analysis (Analysed n/…)');
await form.scrollIntoViewIfNeeded();
await form.locator('textarea').fill('Root cause: PSP sandbox down, fixed in SHOP-1234');
await form.locator('select').selectOption('NOT_INVESTIGATED');
await jp.waitForTimeout(800);
await form.locator('select').selectOption('INVESTIGATED');
await jp.waitForTimeout(1500);
if (shots) await jp.screenshot({ path: `${shots}/20-jtm-run-view.png` });
await jp.reload();
check(await jp.locator(`form.jtm-triage[data-test-case-id="${id}"] select`).inputValue() === 'INVESTIGATED', 'JTM edit persisted (reload)');

await fac.evaluate((r) => window.__facility.sync.pull(r), RUN);
const e = await fac.evaluate(([r, id]) => window.__facility.triage.entry(r, id), [RUN, id]);
check(e.state === 'INVESTIGATED' && e.comment === 'Root cause: PSP sandbox down, fixed in SHOP-1234', `3D shows the JTM edit (${JSON.stringify(e)})`);
check((await fac.locator('.hud-toast').textContent()).includes('by'), 'toast names who changed it');
if (shots) await fac.screenshot({ path: `${shots}/21-facility-after-jtm-edit.png` });
if (PLUGIN) {
  await fac.evaluate(() => document.exitPointerLock()); // = Esc
  await fac.waitForFunction(() => window.__facility.state === 'menu', null, { timeout: 10000 });
  await fac.getByText('Open run in JTM').click();
  await fac.waitForURL(JRUN, { timeout: 15000 });
  check(true, '"Open run in JTM" leads to the run view');
}
await b.close();
console.log(fails ? `${fails} failed` : 'e2e passed');
process.exit(fails ? 1 : 0);
