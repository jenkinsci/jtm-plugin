#!/usr/bin/env node
/**
 * Generates the sample run archive under public/data/runs and the sample
 * log files under public/attachments from scripts/sample-data/template-run.json.
 *
 * The template holds the hand-written failure details (one realistic failure
 * per test). This script derives a consistent run history from it: statuses per
 * build, per-test history, run counts and an index for the run archive.
 *
 *   node scripts/generate-sample-data.mjs     (or: npm run sample-data)
 *
 * Output is deterministic and committed, so the app needs no build step for data.
 */
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { buildCatalog, failureFor, kindFor } from './sample-data/catalog.mjs';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const template = JSON.parse(readFileSync(join(root, 'scripts/sample-data/template-run.json'), 'utf8'));
const outRuns = join(root, 'public/data/runs');
mkdirSync(outRuns, { recursive: true });

const P = 'PASSED', F = 'FAILED', S = 'SKIPPED', W = 'PENDING';
const IDS = ['TC-101', 'TC-117', 'TC-311', 'TC-204'];

/** Newest first per stream. `s` = statuses in IDS order. */
const streams = [
  {
    jobName: 'shop-backend/main', branch: 'main', environment: 'staging-eu', name: 'Nightly regression',
    runs: [
      { build: 413, at: '2026-12-04T14:00:05Z', s: [P, F, W, W], status: 'RUNNING', name: 'On-demand regression' },
      { build: 412, at: '2026-12-04T02:00:13Z', s: [P, F, F, F] },
      { build: 411, at: '2026-12-03T02:00:09Z', s: [P, P, P, F] },
      { build: 410, at: '2026-12-02T02:00:11Z', s: [P, F, F, F] },
      { build: 409, at: '2026-12-01T02:00:07Z', s: [P, P, P, P] },
      { build: 408, at: '2026-11-30T02:00:12Z', s: [P, P, P, P] },
      { build: 407, at: '2026-11-29T02:00:10Z', s: [P, P, F, P] },
      { build: 406, at: '2026-11-28T02:00:08Z', s: [P, P, P, P] },
      { build: 405, at: '2026-11-27T02:00:14Z', s: [P, P, P, P] },
      { build: 404, at: '2026-11-26T02:00:06Z', s: [P, P, S, S], status: 'ABORTED' },
      { build: 403, at: '2026-11-25T02:00:10Z', s: [P, P, P, P] },
    ],
  },
  {
    jobName: 'shop-backend/feature-vat-rounding', branch: 'feature/vat-rounding', environment: 'staging-eu', name: 'Branch verification',
    runs: [
      { build: 12, at: '2026-12-04T09:31:40Z', s: [P, P, P, P] },
      { build: 11, at: '2026-12-03T16:12:02Z', s: [P, P, P, F] },
    ],
  },
];

const PASS_DURATION = { 'TC-101': 412, 'TC-117': 655, 'TC-311': 9840, 'TC-204': 31 };
const FAILURE_FIELDS = ['summary', 'expected', 'actual', 'errorMessage', 'stackTrace', 'attachmentUrl', 'attachments', 'log'];
const slug = (s) => s.replace(/[^a-z0-9]+/gi, '-').replace(/^-|-$/g, '').toLowerCase();

const index = [];

/** Writes one run file and adds its summary to the index. */
function emit(stream, run, results) {
  const durationMs = results.reduce((a, r) => a + r.durationMs, 0) + 20_000;
  const runStatus = run.status ?? (results.some((r) => r.status === F) ? 'FAILED' : 'PASSED');
  const doc = {
    id: slug(`${stream.jobName}-${run.build}`),
    name: run.name ?? stream.name,
    jobName: stream.jobName,
    buildNumber: run.build,
    branch: stream.branch,
    commitId: hash(`${stream.jobName}${run.build}`).toString(16).slice(0, 7).padStart(7, '0'),
    environment: stream.environment,
    status: runStatus,
    startedAt: run.at,
    ...(runStatus === 'RUNNING' ? {} : { finishedAt: new Date(Date.parse(run.at) + durationMs).toISOString() }),
    results,
  };
  writeFileSync(join(outRuns, `${doc.id}.json`), JSON.stringify(doc, null, 2) + '\n');
  index.push({
    id: doc.id, name: doc.name, jobName: doc.jobName, buildNumber: doc.buildNumber, branch: doc.branch,
    environment: doc.environment, status: doc.status, startedAt: doc.startedAt, finishedAt: doc.finishedAt,
    counts: {
      total: results.length,
      passed: results.filter((r) => r.status === P).length,
      failed: results.filter((r) => r.status === F).length,
      skipped: results.filter((r) => r.status === S).length,
      pending: results.filter((r) => r.status === W).length,
    },
  });
}

/** A template test (hand-written failure details) with the given status. */
function templateResult(id, status) {
  const base = structuredClone(template.results.find((r) => r.testCaseId === id));
  if (status !== F) {
    for (const f of FAILURE_FIELDS) delete base[f];
    base.durationMs = status === P ? PASS_DURATION[id] : 0;
  }
  base.status = status;
  return base;
}

// ---------------------------------------------------------------- small runs (4 tests)
for (const stream of streams) {
  stream.runs.forEach((run, i) => {
    const older = stream.runs.slice(i + 1, i + 6);
    const results = IDS.map((id, t) => ({
      ...templateResult(id, run.s[t]),
      history: older.map((o) => ({ buildNumber: o.build, status: o.s[t] })),
    }));
    emit(stream, run, results);
  });
}

// ---------------------------------------------------------------- large runs (~220 tests)
{
  const catalog = buildCatalog();
  const byGroup = (g) => catalog.filter((t) => t.group === g);
  /** First n tests of a group in a fixed pseudo-random order. */
  const pickFrom = (g, n, seed) => {
    const r = lcg(seed);
    return [...byGroup(g)].map((t) => [r(), t]).sort((a, b) => a[0] - b[0]).slice(0, n).map(([, t]) => t.testCaseId);
  };
  const failing88 = [
    ...pickFrom('Payment', 7, 1), ...pickFrom('Search', 4, 2), ...pickFrom('UI Testing', 3, 3),
    ...pickFrom('Database Testing', 2, 4), ...pickFrom('API Testing', 2, 5), ...pickFrom('Security', 1, 6),
  ];
  const stream = {
    jobName: 'shop-platform/nightly-full', branch: 'main', environment: 'staging-eu', name: 'Full regression (all suites)',
    runs: [
      {
        build: 88, at: '2026-12-04T03:30:02Z',
        failed: new Set(failing88), skipped: new Set(pickFrom('Performance', 3, 9)),
        template: { 'TC-101': P, 'TC-117': F, 'TC-311': F, 'TC-204': F },
      },
      {
        build: 87, at: '2026-12-03T03:30:04Z',
        failed: new Set([...pickFrom('Payment', 5, 1), ...pickFrom('Search', 4, 2), ...pickFrom('Database Testing', 1, 4), ...pickFrom('Performance', 1, 10)]),
        skipped: new Set(),
        template: { 'TC-101': P, 'TC-117': P, 'TC-311': P, 'TC-204': F },
      },
      {
        build: 86, at: '2026-12-02T03:30:01Z',
        failed: new Set([...pickFrom('Payment', 2, 1), ...pickFrom('UI Testing', 1, 3)]),
        skipped: new Set(),
        template: { 'TC-101': P, 'TC-117': P, 'TC-311': P, 'TC-204': P },
      },
    ],
  };
  const statusIn = (run, id) => run.template[id] ?? (run.failed.has(id) ? F : run.skipped.has(id) ? S : P);
  stream.runs.forEach((run, i) => {
    const older = stream.runs.slice(i + 1);
    const history = (id) => older.map((o) => ({ buildNumber: o.build, status: statusIn(o, id) }));
    const results = [
      ...IDS.map((id) => ({ ...templateResult(id, statusIn(run, id)), history: history(id) })),
      ...catalog.map((t) => {
        const status = statusIn(run, t.testCaseId);
        const r = lcg(hash(t.testCaseId + run.build));
        const res = {
          testCaseId: t.testCaseId, name: t.name, group: t.group, status,
          durationMs: status === S ? 0 : Math.round(t.baseMs * (0.8 + r() * 0.4)),
        };
        if (status === F) {
          // Same test fails the same way in every run: kind/details seeded by id only.
          const fr = lcg(hash(t.testCaseId));
          const kind = kindFor(t.group, fr);
          Object.assign(res, failureFor(t, kind, fr));
          if (kind === 'timeout') res.durationMs = 10_000 + Math.round(r() * 300);
        }
        return { ...res, history: history(t.testCaseId) };
      }),
    ];
    emit(stream, run, results);
  });
}
index.sort((a, b) => b.startedAt.localeCompare(a.startedAt));
writeFileSync(join(outRuns, 'index.json'), JSON.stringify(index, null, 2) + '\n');

// ---------------------------------------------------------------- log files
const rnd = lcg(42);
const pick = (a) => a[Math.floor(rnd() * a.length)];

function serviceLog() {
  const lines = [];
  let t = Date.parse('2026-12-04T02:02:25.000Z');
  const ts = () => new Date(t).toISOString().slice(11, 23);
  const threads = ['http-nio-8080-exec-1', 'http-nio-8080-exec-4', 'http-nio-8080-exec-7', 'scheduling-1', 'psp-client-2'];
  const noise = [
    () => `INFO  [${pick(threads)}] c.e.shop.payment.PaymentController : GET /api/v1/payments/${8700 + Math.floor(rnd() * 200)} -> 200 (${3 + Math.floor(rnd() * 20)} ms)`,
    () => `DEBUG [${pick(threads)}] c.e.shop.payment.PaymentRepository : SELECT payment WHERE id=? took ${1 + Math.floor(rnd() * 6)} ms`,
    () => `INFO  [scheduling-1] c.e.shop.payment.ReconciliationJob : reconciled ${Math.floor(rnd() * 12)} payments`,
    () => `DEBUG [psp-client-2] c.e.shop.psp.PspGatewayClient : connection pool leased=${Math.floor(rnd() * 8)}/20 pending=0`,
    () => `INFO  [${pick(threads)}] c.e.shop.payment.PaymentController : POST /api/v1/payments -> 201 (${20 + Math.floor(rnd() * 40)} ms)`,
  ];
  for (let i = 0; i < 640; i++) {
    t += 40 + Math.floor(rnd() * 120);
    if (i === 380) lines.push(`${ts()} WARN  [psp-client-2] c.e.shop.psp.PspGatewayClient : psp-gateway latency high: p95=4812 ms (threshold 2000 ms)`);
    // Pin the key events to the times the test itself logged (see template "log").
    if (i === 455) t = Math.max(t, Date.parse('2026-12-04T02:03:11.204Z'));
    if (i === 600) t = Math.max(t, Date.parse('2026-12-04T02:03:41.290Z'));
    if (i === 455) lines.push(`${ts()} INFO  [http-nio-8080-exec-4] c.e.shop.payment.PaymentController : POST /api/v1/payments/8812/capture (Idempotency-Key=7c1e9a0b)`);
    if (i === 455) lines.push(`${ts()} DEBUG [psp-client-2] c.e.shop.psp.PspGatewayClient : -> POST https://psp-gateway.internal/v2/captures (timeout 30000 ms)`);
    if (i === 520) lines.push(`${ts()} WARN  [psp-client-2] c.e.shop.psp.PspGatewayClient : psp-gateway circuit breaker HALF_OPEN -> OPEN (failure rate 62%)`);
    if (i === 600) {
      lines.push(`${ts()} ERROR [http-nio-8080-exec-4] c.e.shop.payment.CaptureService : capture failed for payment 8812`);
      lines.push('com.example.shop.psp.PspGatewayTimeoutException: Read timed out after 30000 ms (POST /v2/captures)');
      lines.push('\tat com.example.shop.psp.PspGatewayClient.capture(PspGatewayClient.java:142)');
      lines.push('\tat com.example.shop.payment.CaptureService.capture(CaptureService.java:61)');
      lines.push('\tat com.example.shop.payment.PaymentController.capture(PaymentController.java:88)');
      lines.push('Caused by: java.net.SocketTimeoutException: Read timed out');
      lines.push('\tat java.base/sun.nio.ch.NioSocketImpl.timedRead(NioSocketImpl.java:288)');
      lines.push(`${ts()} INFO  [http-nio-8080-exec-4] c.e.shop.payment.PaymentController : POST /api/v1/payments/8812/capture -> 503 (30087 ms)`);
    }
    lines.push(`${ts()} ${pick(noise)()}`);
  }
  return lines.join('\n') + '\n';
}

const httpExchange = `Request method:\tPOST
Request URI:\thttps://staging-eu.shop.example/api/v1/payments/8812/capture
Headers:\tAuthorization=Bearer ***
\t\tIdempotency-Key=7c1e9a0b-55d2-4c31-9f0e-2b8d7c1e9a0b
\t\tAccept=application/json
\t\tContent-Type=application/json
Body:
{
    "amount": 11900,
    "currency": "EUR"
}

HTTP/1.1 503 Service Unavailable
Date: Fri, 04 Dec 2026 02:03:41 GMT
Content-Type: application/json
Retry-After: 30
X-Request-Id: 5f0c2d1e-8a7b-4e3f-9c21-0d6e5b4a3f12

{
    "error": "upstream psp-gateway timed out",
    "paymentId": 8812,
    "retryable": true
}
`;

const browserConsole = `[02:04:20.611] [info] Navigated to https://staging-eu.shop.example/cart
[02:04:21.977] [info] Navigated to https://staging-eu.shop.example/checkout/address
[02:04:24.140] [info] Navigated to https://staging-eu.shop.example/checkout/payment
[02:04:24.388] [warning] [Violation] 'requestAnimationFrame' handler took 62ms
[02:04:26.741] [info] POST https://staging-eu.shop.example/api/v1/payments -> 201
[02:04:26.902] [info] POST https://staging-eu.shop.example/api/v1/payments/9141/capture (pending)
[02:04:56.988] [error] Failed to load resource: the server responded with a status of 503 (Service Unavailable) /api/v1/payments/9141/capture
[02:04:56.990] [error] CheckoutPayment: capture failed {status: 503, error: "upstream psp-gateway timed out", paymentId: 9141}
[02:04:56.991] [info] Toast shown: "Payment could not be processed. Please try again later."
`;

mkdirSync(join(root, 'public/attachments/TC-117'), { recursive: true });
mkdirSync(join(root, 'public/attachments/TC-311'), { recursive: true });
writeFileSync(join(root, 'public/attachments/TC-117/payment-service.log'), serviceLog());
writeFileSync(join(root, 'public/attachments/TC-117/http-exchange.log'), httpExchange);
writeFileSync(join(root, 'public/attachments/TC-311/browser-console.log'), browserConsole);

console.log(`wrote ${index.length} runs + index.json + 3 log files`);

function lcg(seed) {
  let s = seed >>> 0;
  return () => ((s = (Math.imul(s, 1664525) + 1013904223) >>> 0) / 2 ** 32);
}
function hash(str) {
  let h = 2166136261;
  for (const c of str) h = Math.imul(h ^ c.charCodeAt(0), 16777619) >>> 0;
  return h;
}
