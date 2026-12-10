/**
 * Copies sample runs into a running JTM (e.g. the test Jenkins on the VM), so
 * the facility has realistic data there: for every result a test case is
 * created (title = test name, project = sector) unless one with that title and
 * project exists, then the run is posted with those test case ids. Seeding a
 * run again replaces it, including its analysis. The test output (`log`) is
 * sent as systemOut, attachments are uploaded to the result (REST upload);
 * SVG screenshots are rendered to PNG first, as JTM keeps only PNG/JPG/GIF/WebP.
 *
 *   node scripts/seed-jtm.mjs [runId …]
 *   JTM_JENKINS=http://host:8080 JTM_AUTH=user:apiToken node scripts/seed-jtm.mjs
 *
 * JTM_JENKINS is the Jenkins URL incl. context path (default: hpi:run).
 */
import { readFileSync } from 'node:fs';
import { chromium } from 'playwright';

const root = (process.env.JTM_JENKINS ?? 'http://localhost:8080/jenkins').replace(/\/+$/, '');
const ids = process.argv.slice(2).length ? process.argv.slice(2) : ['shop-platform-nightly-full-88'];
const headers = {};
if (process.env.JTM_AUTH) headers.Authorization = `Basic ${Buffer.from(process.env.JTM_AUTH).toString('base64')}`;

let browser;

// Without an API token Jenkins wants a crumb, bound to the session cookie
const crumbRes = await fetch(`${root}/crumbIssuer/api/json`, { headers });
if (crumbRes.ok) {
  const c = await crumbRes.json();
  headers[c.crumbRequestField] = c.crumb;
  const cookie = crumbRes.headers.get('set-cookie');
  if (cookie) headers.Cookie = cookie.split(';')[0];
}

// Existing test cases, by title + project, so seeding twice creates no duplicates
const known = new Map();
for (let page = 0; ; page++) {
  // Trailing slash: without it Jenkins redirects (302), which turns a POST into a GET
  const res = await fetch(`${root}/jtm/api/testcases/?page=${page}&pageSize=200`, { headers, redirect: 'error' });
  if (!res.ok) throw new Error(`listing test cases: ${res.status} ${await res.text()}`);
  const body = await res.json();
  for (const tc of body.items) known.set(`${tc.title}\u0000${tc.projectKey ?? ''}`, tc.id);
  if (!body.hasNext) break;
}

async function testCaseId(r) {
  const key = `${r.name}\u0000${r.group}`;
  if (known.has(key)) return known.get(key);
  const res = await fetch(`${root}/jtm/api/testcases/create`, {
    method: 'POST',
    redirect: 'error',
    headers: { ...headers, 'Content-Type': 'application/json' },
    body: JSON.stringify({ title: r.name, type: 'AUTOMATED', priority: 'MEDIUM', projectKey: r.group, tags: [r.group] }),
  });
  if (!res.ok) throw new Error(`creating test case ${r.name}: ${res.status} ${await res.text()}`);
  const id = (await res.json()).id;
  if (!id) throw new Error(`creating test case ${r.name}: no id in the answer`);
  known.set(key, id);
  return id;
}

for (const id of ids) {
  const run = JSON.parse(readFileSync(new URL(`../public/data/runs/${id}.json`, import.meta.url), 'utf8'));
  const before = known.size;
  const results = [];
  const uploads = [];
  for (const r of run.results) {
    const tc = await testCaseId(r);
    results.push({
      testCaseId: tc, status: r.status, durationMs: r.durationMs,
      errorMessage: r.errorMessage, stackTrace: r.stackTrace, systemOut: r.log,
    });
    for (const a of r.attachments ?? []) uploads.push({ tc, a });
  }
  const body = {
    id: run.id,
    n: run.name, // JTM's JSON name of TestRun.name
    jobName: run.jobName,
    buildNumber: run.buildNumber,
    branch: run.branch,
    environment: run.environment,
    commitId: run.commitId,
    status: run.status,
    startedAt: run.startedAt,
    finishedAt: run.finishedAt,
    results,
  };
  const res = await fetch(`${root}/jtm/api/testruns/create`, {
    method: 'POST',
    redirect: 'error',
    headers: { ...headers, 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  });
  console.log(`${res.ok ? '✓' : '✗'} ${id}: ${res.status} ${res.ok ? `(${results.length} results, ${known.size - before} new test cases)` : await res.text()}`);
  if (!res.ok) {
    process.exitCode = 1;
    continue;
  }
  const first = new Set();
  for (const { tc, a } of uploads) {
    const file = await attachmentFile(a);
    const form = new FormData();
    form.append('file', new Blob([file.data]), file.name);
    // the first file of a result replaces what an earlier seeding stored
    const query = first.has(tc) ? '' : '?replace=true';
    first.add(tc);
    const up = await fetch(`${root}/jtm/api/testruns/${encodeURIComponent(run.id)}/results/${encodeURIComponent(tc)}/attachments${query}`, {
      method: 'POST', redirect: 'error', headers, body: form,
    });
    console.log(`  ${up.ok ? '✓' : '✗'} ${tc} ${file.name}: ${up.status}${up.ok ? '' : ' ' + (await up.text())}`);
    if (!up.ok) process.exitCode = 1;
  }
}
await browser?.close();

/** Bytes and name of a sample attachment; an SVG screenshot becomes a PNG. */
async function attachmentFile(a) {
  const data = readFileSync(new URL(`../public/${a.url}`, import.meta.url));
  if (!a.name.toLowerCase().endsWith('.svg')) return { name: a.name, data };
  browser ??= await chromium.launch();
  const page = await browser.newPage({ viewport: { width: 1280, height: 800 } });
  await page.setContent(`<html><body style="margin:0">${data.toString('utf8')}</body></html>`);
  const svg = page.locator('svg').first();
  const png = await svg.screenshot();
  await page.close();
  return { name: a.name.replace(/\.svg$/i, '.png'), data: png };
}
