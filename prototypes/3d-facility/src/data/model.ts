/**
 * Data model consumed by the 3D facility.
 *
 * Field names deliberately mirror the JTM plugin domain
 * (io.jenkins.plugins.jtm.core.domain.TestRun / TestCaseResult) so that a later
 * adapter for the JTM REST API is a thin mapping, not a redesign.
 * Fields that JTM does not have yet (expected/actual, logs, history, group)
 * are optional and marked as "3D extension".
 */

/** Mirrors TestCaseResult.TestResultStatus. */
export type TestResultStatus =
  | 'PASSED'
  | 'FAILED'
  | 'BLOCKED'
  | 'SKIPPED'
  | 'FALSE_POSITIVE'
  | 'PENDING';

/** Mirrors TestRun.RunStatus. */
export type RunStatus = 'RUNNING' | 'PASSED' | 'FAILED' | 'ABORTED' | 'PARTIAL';

/**
 * Triage state is *separate* from the test result: marking a failure as
 * investigated must never change its result status. Stored client-side for now.
 */
export type TriageState = 'NOT_INVESTIGATED' | 'INVESTIGATED';

/**
 * Any stored or received state as one of the two. "RESOLVED" existed until
 * iteration 9: a failure is never fixed in its own run, so it counts as
 * investigated.
 */
export function toTriageState(s: string | undefined): TriageState {
  return s === 'INVESTIGATED' || s === 'RESOLVED' ? 'INVESTIGATED' : 'NOT_INVESTIGATED';
}

export interface HistoryEntry {
  buildNumber: number;
  status: TestResultStatus;
}

export interface Attachment {
  name: string;
  /** Absolute URL or path relative to the app (later: JTM artifact URL). */
  url: string;
  type: 'image' | 'video' | 'log' | 'other';
  /** Short description, e.g. "Failure state" or "Before submit". */
  caption?: string;
}

export interface TestCaseResult {
  testCaseId: string;
  /** Human readable test name (JTM: TestCase.title). */
  name: string;
  /** Logical group / suite the facility sector is built from (3D extension). */
  group: string;
  status: TestResultStatus;
  durationMs: number;
  errorMessage?: string;
  stackTrace?: string;
  /** JTM's single attachment link. Treated as a screenshot if it is an image. */
  attachmentUrl?: string;
  /** 3D extension: several attachments, e.g. e2e screenshots per step. */
  attachments?: Attachment[];
  /** One-line, human friendly explanation of the failure (3D extension). */
  summary?: string;
  /** 3D extension. */
  expected?: string;
  /** 3D extension. */
  actual?: string;
  /** 3D extension: inline test output (stdout/stderr). Log *files* go to attachments. */
  log?: string;
  /** 3D extension: previous results, newest first. */
  history?: HistoryEntry[];
}

export interface RunCounts {
  total: number;
  passed: number;
  failed: number;
  skipped: number;
  pending: number;
}

/**
 * Lightweight run entry for the run archive (no per-test details).
 * JTM today exposes recent runs via /jtm/api/dashboard/summary; a dedicated
 * GET list endpoint would be needed for the full archive.
 */
export interface TestRunSummary {
  id: string;
  name: string;
  jobName: string;
  buildNumber: number;
  branch?: string;
  environment?: string;
  status: RunStatus;
  startedAt: string;
  finishedAt?: string;
  counts: RunCounts;
}

export interface TestRun {
  id: string;
  /** Id of the run in JTM, if it differs from `id` (triage sync). */
  jtmRunId?: string;
  name: string;
  jobName: string;
  buildNumber: number;
  branch?: string;
  commitId?: string;
  environment?: string;
  status: RunStatus;
  startedAt: string;
  finishedAt?: string;
  results: TestCaseResult[];
}

export function isFailure(r: TestCaseResult): boolean {
  return r.status === 'FAILED' || r.status === 'BLOCKED';
}

const IMAGE_URL = /\.(png|jpe?g|gif|webp|svg)(\?.*)?$/i;

/** All screenshots of a result: image attachments plus JTM's attachmentUrl if it is an image. */
export function screenshotsOf(r: TestCaseResult): Attachment[] {
  const shots = (r.attachments ?? []).filter((a) => a.type === 'image');
  if (r.attachmentUrl && IMAGE_URL.test(r.attachmentUrl) && !shots.some((a) => a.url === r.attachmentUrl)) {
    shots.push({ name: r.attachmentUrl.split('/').pop() ?? 'attachment', url: r.attachmentUrl, type: 'image' });
  }
  return shots;
}

/** Log files attached to a result (type 'log'). */
export function logFilesOf(r: TestCaseResult): Attachment[] {
  return (r.attachments ?? []).filter((a) => a.type === 'log');
}

export function countResults(results: TestCaseResult[]): RunCounts {
  const c: RunCounts = { total: results.length, passed: 0, failed: 0, skipped: 0, pending: 0 };
  for (const r of results) {
    if (r.status === 'PASSED' || r.status === 'FALSE_POSITIVE') c.passed++;
    else if (isFailure(r)) c.failed++;
    else if (r.status === 'SKIPPED') c.skipped++;
    else c.pending++;
  }
  return c;
}
