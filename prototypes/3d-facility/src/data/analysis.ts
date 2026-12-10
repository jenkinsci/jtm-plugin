import { formatDuration } from './format';
import { isFailure, type TestCaseResult, type TestRun, type TriageState } from './model';
import type { TriageEntry } from './triage';

/**
 * Pure helpers for the analysis workflow (iteration 5, UX review):
 * same-error clusters and a shareable triage report. No DOM, unit tested.
 */

/**
 * Key for "same error": the error message with whitespace normalised.
 * Deliberately strict (no number masking): "<200> but was <500>" and
 * "<200> but was <503>" are different causes, and a wrong grouping costs more
 * than a missed one. Failures without a message never group.
 */
export function errorSignature(r: TestCaseResult): string | undefined {
  const msg = r.errorMessage?.replace(/\s+/g, ' ').trim();
  return msg ? msg : undefined;
}

/** testCaseId → ids of all failures with the same error (incl. itself), only for groups of 2+. */
export function sameErrorClusters(results: TestCaseResult[]): Map<string, string[]> {
  const bySig = new Map<string, string[]>();
  for (const r of results) {
    if (!isFailure(r)) continue;
    const sig = errorSignature(r);
    if (sig) bySig.set(sig, [...(bySig.get(sig) ?? []), r.testCaseId]);
  }
  const out = new Map<string, string[]>();
  for (const ids of bySig.values()) if (ids.length > 1) for (const id of ids) out.set(id, ids);
  return out;
}

/** Number of distinct causes to look at: clusters count once. */
export function distinctErrors(results: TestCaseResult[]): number {
  const seen = new Set<string>();
  let n = 0;
  for (const r of results) {
    if (!isFailure(r)) continue;
    const sig = errorSignature(r);
    if (!sig) n++;
    else if (!seen.has(sig)) {
      seen.add(sig);
      n++;
    }
  }
  return n;
}

const LABEL: Record<TriageState, string> = { NOT_INVESTIGATED: 'open', INVESTIGATED: 'investigated' };

/**
 * Markdown report of the triage of one run, grouped by error so a ticket or
 * chat post lists each cause once. Order: open first, then by group / id.
 */
export function triageReport(
  run: TestRun,
  entryOf: (testCaseId: string) => TriageEntry,
  opts: { durationMs?: number; now?: Date } = {},
): string {
  const failures = run.results.filter(isFailure);
  const bySig = new Map<string, TestCaseResult[]>();
  for (const r of failures) {
    const key = errorSignature(r) ?? `#${r.testCaseId}`;
    bySig.set(key, [...(bySig.get(key) ?? []), r]);
  }
  const done = failures.filter((r) => entryOf(r.testCaseId).state !== 'NOT_INVESTIGATED').length;
  const lines = [
    `## Triage #${run.buildNumber} ${run.jobName}`,
    '',
    `${failures.length} failures · ${bySig.size} distinct errors · ${done}/${failures.length} triaged` +
      (opts.durationMs ? ` · analysis time ${formatDuration(opts.durationMs)}` : ''),
    `Run: ${run.name}${run.branch ? ` · ${run.branch}` : ''}${run.environment ? ` · ${run.environment}` : ''} · ${(opts.now ?? new Date()).toISOString().slice(0, 16).replace('T', ' ')}`,
  ];
  const groups = [...bySig.values()].sort((a, b) => openCount(b, entryOf) - openCount(a, entryOf) || b.length - a.length);
  for (const rs of groups) {
    const first = rs[0];
    const err = (first.errorMessage ?? '(no error message)').split('\n').map((l) => l.trim()).filter(Boolean).join(' / ');
    lines.push('', `### ${rs.length > 1 ? `${rs.length}× ` : ''}${oneLine(err, 140)}`);
    for (const r of rs) {
      const e = entryOf(r.testCaseId);
      const note = e.comment ? ` – ${oneLine(e.comment, 400)}` : '';
      lines.push(`- [${e.state === 'NOT_INVESTIGATED' ? ' ' : 'x'}] **${r.testCaseId}** ${r.name} (${r.group}) · ${LABEL[e.state]}${note}`);
    }
  }
  return lines.join('\n') + '\n';
}

function openCount(rs: TestCaseResult[], entryOf: (id: string) => TriageEntry): number {
  return rs.filter((r) => entryOf(r.testCaseId).state === 'NOT_INVESTIGATED').length;
}

function oneLine(s: string, max: number): string {
  const t = s.replace(/\s+/g, ' ').trim();
  return t.length > max ? t.slice(0, max - 1) + '…' : t;
}
