import type { Attachment, HistoryEntry, RunCounts, RunStatus, TestCaseResult, TestResultStatus, TestRun, TestRunSummary } from './model';

/**
 * Everything the 3D app needs from a backend. Async on purpose: the local JSON
 * implementation behaves like the later JTM REST adapter (latency, failures).
 */
export interface TestDataSource {
  /** Runs for the run archive, newest first. */
  listRuns(): Promise<TestRunSummary[]>;
  loadRun(id: string): Promise<TestRun>;
  /** Text content of a log attachment. */
  loadText(url: string): Promise<string>;
}

/** Reads static JSON from /data/runs (served from public/). */
export class LocalJsonSource implements TestDataSource {
  constructor(private readonly base = 'data/runs/') {}

  listRuns(): Promise<TestRunSummary[]> {
    return getJson(`${this.base}index.json`);
  }

  loadRun(id: string): Promise<TestRun> {
    return getJson(`${this.base}${encodeURIComponent(id)}.json`);
  }

  async loadText(url: string): Promise<string> {
    const res = await fetch(url);
    if (!res.ok) throw new Error(`${res.status} ${res.statusText}: ${url}`);
    return res.text();
  }
}

async function getJson<T>(url: string, fetchFn: typeof fetch = (...a) => fetch(...a)): Promise<T> {
  const res = await fetchFn(url, { headers: { Accept: 'application/json' }, cache: 'no-store' });
  if (!res.ok) throw new Error(`${res.status} ${res.statusText}: ${url}`);
  return (await res.json()) as T;
}

/** Run summary as `GET /jtm/runs/json` returns it. */
interface JtmRunSummaryJson {
  id: string;
  name?: string | null;
  jobName?: string | null;
  buildNumber?: number;
  branch?: string | null;
  environment?: string | null;
  status?: RunStatus | null;
  startedAt?: string | null;
  finishedAt?: string | null;
  counts?: Partial<RunCounts>;
}

/** One result as `GET /jtm/runs/{id}/json` returns it. */
interface JtmResultJson {
  testCaseId: string;
  title?: string | null;
  group?: string | null;
  status?: TestResultStatus | null;
  durationMs?: number;
  errorMessage?: string | null;
  stackTrace?: string | null;
  attachmentUrl?: string | null;
  comment?: string | null;
  /** Test output of a failure (JUnit system-out / system-err). */
  systemOut?: string | null;
  systemErr?: string | null;
  /** Screenshots / logs of a failure; `url` relative to the JTM root. */
  attachments?: { name: string; url: string; type: 'image' | 'log' }[];
  history?: HistoryEntry[];
}

interface JtmRunJson extends JtmRunSummaryJson {
  commitId?: string | null;
  results?: JtmResultJson[];
}

/**
 * Runs straight from JTM (`base` e.g. `/jenkins/jtm`, same origin through the
 * Vite proxy): `GET runs/json` for the archive, `GET runs/{id}/json` per run.
 * Maps JTM's fields to the facility model: test output → "Test output" log,
 * JUnit-import attachments → screenshots / log files; expected / actual stay
 * empty (JTM does not split them).
 */
export class JtmDataSource implements TestDataSource {
  private readonly base: string;

  constructor(base: string, private readonly fetchFn: typeof fetch = (...a) => fetch(...a)) {
    this.base = base.replace(/\/+$/, '');
  }

  async listRuns(): Promise<TestRunSummary[]> {
    const body = await getJson<{ runs: JtmRunSummaryJson[] }>(`${this.base}/runs/json?limit=200`, this.fetchFn);
    return body.runs.map((r) => ({ ...header(r), counts: fullCounts(r.counts) }));
  }

  async loadRun(id: string): Promise<TestRun> {
    const r = await getJson<JtmRunJson>(`${this.base}/runs/${encodeURIComponent(id)}/json`, this.fetchFn);
    const raw = r.results ?? [];
    const groups = displayGroups(raw.map((x) => x.group || 'Tests'));
    return {
      ...header(r),
      commitId: r.commitId ?? undefined,
      results: raw.map((x): TestCaseResult => ({
        testCaseId: x.testCaseId,
        name: x.title || x.testCaseId,
        group: groups.get(x.group || 'Tests')!,
        status: x.status ?? 'PENDING',
        durationMs: x.durationMs ?? 0,
        errorMessage: x.errorMessage ?? undefined,
        stackTrace: x.stackTrace ?? undefined,
        attachmentUrl: x.attachmentUrl ?? undefined,
        log: testOutput(x),
        attachments: x.attachments?.length
          ? x.attachments.map((a): Attachment => ({ name: a.name, url: `${this.base}/${a.url}`, type: a.type }))
          : undefined,
        history: x.history?.length ? x.history : undefined,
      })),
    };
  }

  async loadText(url: string): Promise<string> {
    const res = await this.fetchFn(url);
    if (!res.ok) throw new Error(`${res.status} ${res.statusText}: ${url}`);
    return res.text();
  }
}

/** stdout, then stderr under a marker line; else the result comment. */
function testOutput(x: JtmResultJson): string | undefined {
  const parts = [x.systemOut, x.systemErr ? `--- stderr ---\n${x.systemErr}` : undefined].filter(Boolean);
  if (parts.length) return parts.join('\n');
  return x.comment && x.comment !== 'skipped' ? x.comment : undefined;
}

function header(r: JtmRunSummaryJson): Omit<TestRunSummary, 'counts'> {
  return {
    id: r.id,
    name: r.name || r.id,
    jobName: r.jobName || '—',
    buildNumber: r.buildNumber ?? 0,
    branch: r.branch ?? undefined,
    environment: r.environment ?? undefined,
    status: r.status ?? 'RUNNING',
    startedAt: r.startedAt ?? new Date(0).toISOString(),
    finishedAt: r.finishedAt ?? undefined,
  };
}

function fullCounts(c: Partial<RunCounts> | undefined): RunCounts {
  return { total: c?.total ?? 0, passed: c?.passed ?? 0, failed: c?.failed ?? 0, skipped: c?.skipped ?? 0, pending: c?.pending ?? 0 };
}

/**
 * Readable sector names: JUnit imports group by class ("com.shop.pay.CheckoutTest"),
 * the facility shows the simple name unless two classes share it.
 */
export function displayGroups(groups: string[]): Map<string, string> {
  // Only qualified class names (last part capitalised): "checkout.spec.ts" stays a file name
  const simple = (g: string) => (/^[\w$]+(\.[\w$]+)*\.[A-Z][\w$]*$/.test(g) ? g.slice(g.lastIndexOf('.') + 1) : g);
  const unique = [...new Set(groups)];
  const uses = new Map<string, number>();
  unique.forEach((g) => uses.set(simple(g), (uses.get(simple(g)) ?? 0) + 1));
  return new Map(unique.map((g) => [g, uses.get(simple(g))! > 1 ? g : simple(g)]));
}
