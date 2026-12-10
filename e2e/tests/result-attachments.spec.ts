/**
 * Failure details end to end: screenshots, logs and output of results from all
 * three sources (JUnit import, publishJTMResults, REST upload), how the run page
 * shows and serves them, the failure analysis (triage) on top of them, and that
 * they go away with the run. Never resets JTM data: every test makes its own
 * test cases, jobs and runs with a unique suffix.
 */
import { test, expect, type APIRequestContext, type APIResponse, type Page } from '@playwright/test';

const user = process.env.JENKINS_USER || 'testtest';
const password = process.env.JENKINS_PASSWORD || 'testtest';

/** 48x32 PNG, red over blue. */
const PNG_BASE64 =
  'iVBORw0KGgoAAAANSUhEUgAAADAAAAAgCAIAAADbtmxLAAAAOklEQVR4nO3OQQ0AMAgEMOTgX8Vk8UfAbsmaVEDrdD+l4gMhISGh9EBISOh2KB3YhISEhNKEhIS+Cw2OZJBbI02+pAAAAABJRU5ErkJggg==';
const PNG = Buffer.from(PNG_BASE64, 'base64');

const SANDBOX_CSP = "sandbox; default-src 'none'; img-src 'self'; style-src 'unsafe-inline'";

function uid(): string {
  return Date.now().toString(36) + Math.floor(Math.random() * 1e4).toString(36);
}

function delay(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

async function login(page: Page): Promise<void> {
  // /jtm/ is reachable anonymously and does not redirect: go to the login page itself.
  for (let attempt = 0; attempt < 2; attempt++) {
    await page.goto('/login?from=%2Fjtm%2F');
    if (!/\/login(?:\?|$)/.test(page.url())) {
      break; // already logged in
    }
    await page.locator('input[name="j_username"], input#j_username').first().fill(user);
    await page.locator('input[name="j_password"], input#j_password').first().fill(password);
    await page.locator('button[type="submit"], input[type="submit"][name="Submit"]').first().click();
    await page
      .waitForURL((url) => !/\/login(?:\?|$)/.test(url.pathname + url.search), { timeout: 30_000 })
      .catch(() => undefined);
    if (!/\/login(?:\?|$)/.test(page.url())) {
      break;
    }
  }
  await page.goto('/jtm/runs/?jtmAllProjects=1');
  expect(page.url()).not.toContain('/login');
  const me = await page.request.get('/whoAmI/api/json');
  expect((await me.json()).authenticated, 'logged in').toBeTruthy();
}

/** Crumb header for the browser session (page.request shares its cookies). */
async function crumb(request: APIRequestContext): Promise<Record<string, string>> {
  const res = await request.get('/crumbIssuer/api/json');
  expect(res.status(), 'crumb issuer').toBe(200);
  const body = await res.json();
  return { [body.crumbRequestField]: body.crumb };
}

async function postJson(request: APIRequestContext, path: string, data: unknown): Promise<APIResponse> {
  return request.post(path, {
    headers: { ...(await crumb(request)), 'Content-Type': 'application/json' },
    data: JSON.stringify(data),
  });
}

async function upload(
  request: APIRequestContext,
  runId: string,
  testCaseId: string,
  name: string,
  buffer: Buffer,
  query = ''
): Promise<APIResponse> {
  return request.post(`/jtm/api/testruns/${runId}/results/${testCaseId}/attachments${query}`, {
    headers: await crumb(request),
    multipart: { file: { name, mimeType: 'application/octet-stream', buffer } },
  });
}

async function createCase(request: APIRequestContext, title: string): Promise<string> {
  const res = await postJson(request, '/jtm/api/testcases/create', {
    title,
    type: 'AUTOMATED',
    priority: 'HIGH',
  });
  expect(res.status(), await res.text()).toBe(201);
  return (await res.json()).id;
}

type RunJson = {
  id: string;
  results: Array<{
    testCaseId: string;
    status: string;
    systemOut?: string | null;
    systemErr?: string | null;
    triageState?: string | null;
    attachments: Array<{ name: string; url: string; type: string; size: number }>;
  }>;
};

async function runJson(request: APIRequestContext, runId: string): Promise<RunJson> {
  const res = await request.get(`/jtm/runs/${runId}/json`);
  expect(res.status(), `run json ${runId}`).toBe(200);
  return res.json();
}

function resultOf(run: RunJson, testCaseId: string) {
  const r = run.results.find((x) => x.testCaseId === testCaseId);
  expect(r, `result ${testCaseId} in ${run.id}`).toBeTruthy();
  return r!;
}

/** Creates (or replaces) a job from config.xml and runs it; returns its console text. */
async function runJob(request: APIRequestContext, name: string, configXml: string): Promise<string> {
  const headers = await crumb(request);
  const exists = await request.get(`/job/${name}/api/json`);
  if (exists.status() === 200) {
    await request.post(`/job/${name}/doDelete`, { headers, maxRedirects: 0 });
  }
  const created = await request.post(`/createItem?name=${encodeURIComponent(name)}`, {
    headers: { ...headers, 'Content-Type': 'application/xml' },
    data: configXml,
  });
  expect(created.status(), `create job ${name}: ${await created.text()}`).toBe(200);
  const queued = await request.post(`/job/${name}/build`, { headers, maxRedirects: 0 });
  expect([200, 201, 302]).toContain(queued.status());

  let result: string | null = null;
  for (let i = 0; i < 90 && !result; i++) {
    await delay(2000);
    const b = await request.get(`/job/${name}/1/api/json`);
    if (b.status() === 200) {
      result = (await b.json()).result;
    }
  }
  const log = await (await request.get(`/job/${name}/1/consoleText`)).text();
  expect(result, `build of ${name} finished:\n${log}`).toBe('SUCCESS');
  return log;
}

function xmlEscape(s: string): string {
  return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
}

/** The <details> block of one failure, found by text only it contains. */
function detailsWith(page: Page, text: string) {
  return page.locator('details.jtm-result-details').filter({ hasText: text });
}

async function expectImageLoaded(page: Page, img: ReturnType<Page['locator']>): Promise<void> {
  await expect(img).toBeVisible();
  await expect
    .poll(() => img.evaluate((el) => (el as HTMLImageElement).complete && (el as HTMLImageElement).naturalWidth))
    .toBe(48);
}

test.describe('JTM result attachments', () => {
  test.describe.configure({ mode: 'serial' });

  test.beforeEach(async ({ page }) => {
    test.skip(!!process.env.JENKINS_SKIP_E2E, 'JENKINS_SKIP_E2E is set');
    await login(page);
  });

  test('REST: upload, list, serve sandboxed, replace, reject and keep on upsert', async ({ page }) => {
    const request = page.request;
    const id = uid();
    const tc = await createCase(request, `REST upload ${id}`);

    // A run with one failure; an attachments list in the JSON must be ignored
    const created = await postJson(request, '/jtm/api/testruns/create', {
      n: `REST attachments ${id}`,
      jobName: `rest-${id}`,
      buildNumber: 1,
      status: 'FAILED',
      results: [
        {
          testCaseId: tc,
          status: 'FAILED',
          durationMs: 1200,
          errorMessage: `Expected total 59.90 (${id})`,
          systemOut: `out-${id}\n` + 'x'.repeat(70 * 1024),
          systemErr: `err-${id}`,
          attachments: [{ name: 'fake.png', file: '0-fake.png', kind: 'IMAGE', size: 1 }],
        },
      ],
    });
    expect(created.status(), await created.text()).toBe(201);
    const runId: string = (await created.json()).id;

    let run = await runJson(request, runId);
    let r = resultOf(run, tc);
    expect(r.attachments).toEqual([]);
    // output cut to its last 64 KB, marked
    expect(r.systemOut).toMatch(/^… \(\d+ characters cut\)/);
    expect(r.systemOut!.length).toBeLessThan(66 * 1024);
    expect(r.systemErr).toBe(`err-${id}`);

    // uploads
    const shot = await upload(request, runId, tc, 'checkout failed.png', PNG);
    expect(shot.status(), await shot.text()).toBe(201);
    const shotBody = await shot.json();
    expect(shotBody).toMatchObject({ name: 'checkout failed.png', file: '0-checkout_failed.png', type: 'image', size: PNG.length });
    expect(shotBody.url).toContain(`/jtm/runs/${runId}/attachment/${tc}/0-checkout_failed.png`);

    const log = await upload(request, runId, tc, 'server.log', Buffer.from(`POST /checkout 500 ${id}\n`));
    expect(log.status()).toBe(201);
    expect((await log.json()).type).toBe('log');
    const txt = await upload(request, runId, tc, 'notes.txt', Buffer.from('<script>alert(1)</script>'));
    expect(txt.status()).toBe(201);

    // rejected: type, empty, unknown result / run, no crumb
    for (const name of ['evil.html', 'trace.zip', 'video.webm', 'noext']) {
      const bad = await upload(request, runId, tc, name, Buffer.from('x'));
      expect(bad.status(), name).toBe(400);
      expect((await bad.json()).message).toContain('Only images');
    }
    expect((await upload(request, runId, tc, 'empty.log', Buffer.alloc(0))).status()).toBe(400);
    expect((await upload(request, runId, 'TC-NOPE-' + id, 'a.log', Buffer.from('x'))).status()).toBe(404);
    expect((await upload(request, 'RUN-NOPE-' + id, tc, 'a.log', Buffer.from('x'))).status()).toBe(404);
    const noCrumb = await request.post(`/jtm/api/testruns/${runId}/results/${tc}/attachments`, {
      multipart: { file: { name: 'a.log', mimeType: 'text/plain', buffer: Buffer.from('x') } },
    });
    expect(noCrumb.status()).toBe(403);

    run = await runJson(request, runId);
    r = resultOf(run, tc);
    expect(r.attachments.map((a) => [a.name, a.type])).toEqual([
      ['checkout failed.png', 'image'],
      ['server.log', 'log'],
      ['notes.txt', 'log'],
    ]);

    // served with sandbox CSP and the right content type
    const img = await request.get(`/jtm/runs/${runId}/attachment/${tc}/0-checkout_failed.png`);
    expect(img.status()).toBe(200);
    expect(img.headers()['content-type']).toBe('image/png');
    expect(img.headers()['content-security-policy']).toBe(SANDBOX_CSP);
    expect(img.headers()['x-content-type-options']).toBe('nosniff');
    expect(Buffer.compare(await img.body(), PNG)).toBe(0);
    const notes = await request.get(`/jtm/runs/${runId}/attachment/${tc}/2-notes.txt`);
    expect(notes.headers()['content-type']).toMatch(/^text\/plain/i);
    expect(notes.headers()['content-security-policy']).toBe(SANDBOX_CSP);
    // no path tricks
    for (const bad of ['..%2F..%2Fconfig.xml', '.hidden', 'missing.png']) {
      expect((await request.get(`/jtm/runs/${runId}/attachment/${tc}/${bad}`)).status(), bad).toBe(404);
    }

    // run page: details with screenshot, output, error output and log links
    await page.goto(`/jtm/runs/${runId}/`);
    const details = detailsWith(page, `err-${id}`);
    await expect(details).toHaveCount(1);
    await expect(details.locator('summary')).toContainText(/1 screenshot/);
    await details.locator('summary').click();
    await expectImageLoaded(page, details.locator('.jtm-result-shots img'));
    // the start of the long output was cut, the cut is marked
    await expect(details.locator('pre.jtm-result-pre').filter({ hasText: /characters cut/ })).toBeVisible();
    await expect(details).not.toContainText(`out-${id}`);
    await expect(details.locator('a.jtm-result-log')).toHaveText(['server.log', 'notes.txt']);
    const [logPage] = await Promise.all([
      page.context().waitForEvent('page'),
      details.locator('a.jtm-result-log', { hasText: 'server.log' }).click(),
    ]);
    await expect(logPage.locator('body')).toContainText(`POST /checkout 500 ${id}`);
    await logPage.close();

    // updating the run over the API keeps the stored files
    const upsert = await postJson(request, '/jtm/api/testruns/create', {
      id: runId,
      n: `REST attachments ${id}`,
      jobName: `rest-${id}`,
      buildNumber: 1,
      status: 'FAILED',
      results: [{ testCaseId: tc, status: 'FAILED', errorMessage: `Expected total 59.90 (${id})` }],
    });
    expect(upsert.status()).toBe(201);
    expect(resultOf(await runJson(request, runId), tc).attachments).toHaveLength(3);

    // replace=true drops the earlier files
    const replaced = await upload(request, runId, tc, 'only.log', Buffer.from('only'), '?replace=true');
    expect(replaced.status()).toBe(201);
    expect((await replaced.json()).file).toBe('0-only.log');
    expect(resultOf(await runJson(request, runId), tc).attachments.map((a) => a.name)).toEqual(['only.log']);
    expect((await request.get(`/jtm/runs/${runId}/attachment/${tc}/0-checkout_failed.png`)).status()).toBe(404);

    // at most 10 per result
    for (let i = 1; i < 10; i++) {
      expect((await upload(request, runId, tc, `step-${i}.log`, Buffer.from(String(i)))).status()).toBe(201);
    }
    const eleventh = await upload(request, runId, tc, 'eleven.log', Buffer.from('11'));
    expect(eleventh.status()).toBe(400);
    expect((await eleventh.json()).message).toContain('At most 10');

    // deleting the run deletes its files
    const del = await request.post(`/jtm/runs/${runId}/deleteRun`, { headers: await crumb(request), maxRedirects: 0 });
    expect([200, 302]).toContain(del.status());
    expect((await request.get(`/jtm/runs/${runId}/attachment/${tc}/0-only.log`)).status()).toBe(404);
  });

  test('JUnit import: [[ATTACHMENT]] files, output, workspace guard, same-error triage', async ({ page }) => {
    const request = page.request;
    const id = uid();
    const job = `jtm-e2e-junit-attach-${id}`;
    const suite = `checkout-${id}.spec.ts`;
    const error = `Error: payment gateway timeout ${id}`;
    const junit = `<?xml version="1.0" encoding="UTF-8"?>
<testsuites><testsuite name="${suite}" tests="4" failures="3">
<testcase classname="${suite}" name="pays by card" time="3.1">
<failure message="${error}">${error}
    at pay (/w/checkout.spec.ts:42:7)</failure>
<system-out>card-out-${id}
[[ATTACHMENT|../test-results/card/test-failed-1.png]]
[[ATTACHMENT|../test-results/card/server.log]]
[[ATTACHMENT|../test-results/card/trace.zip]]
[[ATTACHMENT|/etc/passwd]]
[[ATTACHMENT|/tmp/jtm-outside-${id}.log]]
[[ATTACHMENT|../../../../../../../../tmp/jtm-outside-${id}.log]]
</system-out>
</testcase>
<testcase classname="${suite}" name="pays by invoice" time="2.0">
<failure message="${error}">${error}
    at pay (/w/checkout.spec.ts:58:7)</failure>
<system-out>invoice-out-${id}</system-out>
</testcase>
<testcase classname="${suite}" name="pays by voucher" time="1.0">
<failure message="Error: voucher expired ${id}">Error: voucher expired ${id}</failure>
<system-err>voucher-err-${id}</system-err>
</testcase>
<testcase classname="${suite}" name="lists cart" time="0.5"><system-out>passed-out-${id}</system-out></testcase>
</testsuite></testsuites>`;
    const script = [
      'set -e',
      'mkdir -p test-results/card reports',
      `echo '${PNG_BASE64}' | base64 -d > test-results/card/test-failed-1.png`,
      `printf 'GET /cart 200\\nPOST /pay 504 ${id}\\n' > test-results/card/server.log`,
      'echo zip > test-results/card/trace.zip',
      `echo secret > /tmp/jtm-outside-${id}.log`,
      "cat > reports/junit.xml <<'JUNIT'",
      junit,
      'JUNIT',
    ].join('\n');
    const config = `<?xml version='1.1' encoding='UTF-8'?>
<project>
  <builders><hudson.tasks.Shell><command>${xmlEscape(script)}</command></hudson.tasks.Shell></builders>
  <publishers>
    <io.jenkins.plugins.jtm.postbuild.JtmImportJUnitRecorder>
      <junitFile>reports/junit.xml</junitFile><runId></runId><runName>JUnit attachments ${id}</runName>
      <projectScope></projectScope><createMissingTestCases>true</createMissingTestCases>
    </io.jenkins.plugins.jtm.postbuild.JtmImportJUnitRecorder>
  </publishers>
</project>`;
    const console = await runJob(request, job, config);
    expect(console).toContain('attachments: 2');
    // existing files outside the workspace are refused (absolute and via ..); /etc/passwd has no kept type
    expect(console).toContain(`attachment not found in the workspace: /tmp/jtm-outside-${id}.log`);
    expect(console).toContain(`attachment not found in the workspace: ../../../../../../../../tmp/jtm-outside-${id}.log`);
    expect(console).not.toContain('/etc/passwd');
    const runId = /into run (\S+)/.exec(console)?.[1];
    expect(runId, console).toBeTruthy();

    const run = await runJson(request, runId!);
    expect(run.results).toHaveLength(4);
    const card = run.results.find((r) => (r.systemOut || '').includes(`card-out-${id}`))!;
    const invoice = run.results.find((r) => (r.systemOut || '').includes(`invoice-out-${id}`))!;
    const voucher = run.results.find((r) => (r.systemErr || '').includes(`voucher-err-${id}`))!;
    expect(card && invoice && voucher, JSON.stringify(run.results, null, 1)).toBeTruthy();
    expect(card.attachments.map((a) => a.name)).toEqual(['test-failed-1.png', 'server.log']);
    // attachment lines are not part of the stored output; passed tests keep no output
    expect(card.systemOut).not.toContain('[[ATTACHMENT');
    expect(run.results.some((r) => (r.systemOut || '').includes(`passed-out-${id}`))).toBeFalsy();

    // run page: screenshot and log of the card failure
    await page.goto(`/jtm/runs/${runId}/`);
    const details = detailsWith(page, `card-out-${id}`);
    await details.locator('summary').click();
    await expectImageLoaded(page, details.locator('.jtm-result-shots img'));
    const logHref = await details.locator('a.jtm-result-log').getAttribute('href');
    expect(await (await request.get(logHref!)).text()).toContain(`POST /pay 504 ${id}`);
    await expect(page.locator('.jtm-result-details').filter({ hasText: `voucher-err-${id}` })).toHaveCount(1);

    // triage: analyse the card failure, apply to the other failure with the same error
    const cardForm = page.locator(`form.jtm-triage[data-test-case-id="${card.testCaseId}"]`);
    const invoiceForm = page.locator(`form.jtm-triage[data-test-case-id="${invoice.testCaseId}"]`);
    const voucherForm = page.locator(`form.jtm-triage[data-test-case-id="${voucher.testCaseId}"]`);
    await expect(cardForm.locator('.jtm-triage__same-toggle')).toHaveText('same error ×2');
    await expect(voucherForm.locator('.jtm-triage__apply')).toHaveCount(0);
    const ticket = `https://jira.example.com/browse/PAY-${id.length}42`;
    const note = `gateway down ${id}, see ${ticket}.`;
    await cardForm.locator('.jtm-triage__note').fill(note);
    // the link becomes a chip while typing, before it is saved
    const chip = cardForm.locator('a.jtm-triage__link');
    await expect(chip).toHaveText(`PAY-${id.length}42`);
    await expect(chip).toHaveAttribute('href', ticket);
    await expect(chip).toHaveAttribute('target', '_blank');
    await expect(chip).toHaveAttribute('rel', 'noopener noreferrer');
    await cardForm.locator('.jtm-triage__note').blur();
    await expect(cardForm.locator('.jtm-triage__saved')).toContainText('saved');
    await expect(cardForm.locator('.jtm-triage__state')).toHaveValue('INVESTIGATED');
    await cardForm.locator('.jtm-triage__apply').click();
    await expect(invoiceForm.locator('.jtm-triage__state')).toHaveValue('INVESTIGATED');
    await expect(invoiceForm.locator('.jtm-triage__note')).toHaveValue(note);
    await expect(invoiceForm.locator('a.jtm-triage__link')).toHaveAttribute('href', ticket);

    await page.reload();
    // chips are rendered by the server too
    await expect(cardForm.locator('a.jtm-triage__link')).toHaveAttribute('href', ticket);
    await expect(invoiceForm.locator('a.jtm-triage__link')).toHaveText(`PAY-${id.length}42`);
    await expect(voucherForm.locator('a.jtm-triage__link')).toHaveCount(0);
    // a click opens the ticket in a new tab (answered here: the host does not exist)
    await page.context().route('https://jira.example.com/**', (route) =>
      route.fulfill({ status: 200, contentType: 'text/html', body: '<title>ticket</title>' })
    );
    const [ticketPage] = await Promise.all([
      page.context().waitForEvent('page'),
      cardForm.locator('a.jtm-triage__link').click(),
    ]);
    await ticketPage.waitForLoadState();
    expect(ticketPage.url()).toBe(ticket);
    await ticketPage.close();
    await page.context().unrouteAll();
    await expect(invoiceForm.locator('.jtm-triage__state')).toHaveValue('INVESTIGATED');
    await expect(voucherForm.locator('.jtm-triage__state')).toHaveValue('NOT_INVESTIGATED');

    // triage never changes the result
    const after = await runJson(request, runId!);
    expect(after.results.filter((r) => r.status === 'FAILED')).toHaveLength(3);

    // Markdown report groups by error and carries the note
    const report = await (await request.get(`/jtm/runs/${runId}/triageReport`)).text();
    expect(report).toContain(`gateway down ${id}`);
    expect(report).toContain(`payment gateway timeout ${id}`);
    expect(report).toContain(`voucher expired ${id}`);
  });

  test('publishJTMResults: attachments and output from a pipeline', async ({ page }) => {
    const request = page.request;
    const id = uid();
    const tcFail = await createCase(request, `Pipeline failure ${id}`);
    const tcPass = await createCase(request, `Pipeline pass ${id}`);
    const results = {
      runName: `Pipeline attachments ${id}`,
      results: [
        {
          testCaseId: tcFail,
          status: 'FAILED',
          durationMs: 3120,
          errorMessage: `Expected cart total 59.90 but was 0.00 (${id})`,
          stackTrace: `AssertionError: Expected cart total\n    at checkout.spec.ts:42`,
          systemOut: `pipe-out-${id}\n[[ATTACHMENT|ignored.png]]`,
          systemErr: `pipe-err-${id}`,
          attachments: ['shots/checkout-failed.png', 'out/server.log', 'out/trace.zip', `../../../../../../../../tmp/jtm-outside-p-${id}.log`, `/tmp/jtm-outside-p-${id}.log`, '/etc/passwd', 'missing.png'],
        },
        { testCaseId: tcPass, status: 'PASSED', durationMs: 800 },
      ],
    };
    const pipeline = `node {
  writeFile file: 'out/shots/checkout-failed.png', encoding: 'Base64', text: '${PNG_BASE64}'
  writeFile file: 'out/server.log', text: 'POST /checkout 500 ${id}'
  writeFile file: 'out/trace.zip', text: 'zip'
  writeFile file: '/tmp/jtm-outside-p-${id}.log', text: 'secret'
  writeFile file: 'out/results.json', text: '''${JSON.stringify(results).replace(/\\/g, '\\\\')}'''
  def runId = publishJTMResults(resultsFile: 'out/results.json')
  echo "JTM run: \${runId}"
}`;
    const config = `<?xml version='1.1' encoding='UTF-8'?>
<flow-definition plugin="workflow-job">
  <definition class="org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition" plugin="workflow-cps">
    <script>${xmlEscape(pipeline)}</script>
    <sandbox>true</sandbox>
  </definition>
</flow-definition>`;
    const console = await runJob(request, `jtm-e2e-pipeline-attach-${id}`, config);
    expect(console).toContain('Attachments: 2');
    for (const p of [`../../../../../../../../tmp/jtm-outside-p-${id}.log`, `/tmp/jtm-outside-p-${id}.log`, 'missing.png']) {
      expect(console).toContain(`attachment not found in the workspace: ${p}`);
    }
    expect(console).not.toContain('/etc/passwd');
    const runId = /JTM run: (\S+)/.exec(console)?.[1];
    expect(runId, console).toBeTruthy();

    const run = await runJson(request, runId!);
    const r = resultOf(run, tcFail);
    expect(r.status).toBe('FAILED');
    expect(r.attachments.map((a) => [a.name, a.type])).toEqual([
      ['checkout-failed.png', 'image'],
      ['server.log', 'log'],
    ]);
    expect(r.systemOut).toBe(`pipe-out-${id}`);
    expect(r.systemErr).toBe(`pipe-err-${id}`);
    expect(resultOf(run, tcPass).attachments).toEqual([]);

    await page.goto(`/jtm/runs/${runId}/`);
    const details = detailsWith(page, `pipe-err-${id}`);
    await expect(details.locator('summary')).toContainText(/1 screenshot/);
    await details.locator('summary').click();
    await expectImageLoaded(page, details.locator('.jtm-result-shots img'));
    await expect(details).toContainText('AssertionError: Expected cart total');
    await expect(details.locator('a.jtm-result-log')).toHaveText(['server.log']);
  });
});
