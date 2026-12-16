/**
 * Paging of the run archive (pure, unit tested): each corridor of the archive
 * shows GATE_COUNT runs as gates, newest first. Corridor 0 holds the newest
 * runs; a door on its east side leads to the next older ones, a door on the
 * west side back to the newer ones.
 */

/** Gates (runs) per corridor. */
export const GATE_COUNT = 5;

/** Number of corridors for this many runs (at least one, even without runs). */
export function pageCount(runCount: number): number {
  return Math.max(1, Math.ceil(runCount / GATE_COUNT));
}

/** A valid corridor index for this many runs. */
export function clampPage(page: number, runCount: number): number {
  return Math.min(Math.max(0, Math.floor(page) || 0), pageCount(runCount) - 1);
}

/** The runs shown as gates in corridor `page`. */
export function pageRuns<T>(runs: readonly T[], page: number): T[] {
  const p = clampPage(page, runs.length);
  return runs.slice(p * GATE_COUNT, (p + 1) * GATE_COUNT);
}

/** Corridor that shows the run with this id, if it is in the list. */
export function pageOf(runs: ReadonlyArray<{ id: string }>, id: string): number | undefined {
  const i = runs.findIndex((r) => r.id === id);
  return i < 0 ? undefined : Math.floor(i / GATE_COUNT);
}

/** Position range of the runs in corridor `page` (1-based), e.g. "runs 6–10". */
export function pageLabel(page: number, runCount: number): string {
  const p = clampPage(page, runCount);
  const first = p * GATE_COUNT + 1;
  const last = Math.min(runCount, (p + 1) * GATE_COUNT);
  if (last <= first) return last === first ? `run ${first}` : 'no runs';
  return `runs ${first}–${last}`;
}
