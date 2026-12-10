import { toTriageState, type TriageState } from './model';

/**
 * Investigation state per run and test – deliberately separate from the test
 * result: marking a failure as investigated never changes its status.
 *
 * Stored in localStorage. With JTM configured, `TriageSync` (triageSync.ts)
 * mirrors local changes to the server and applies the server state here.
 */
export interface KeyValueStorage {
  getItem(key: string): string | null;
  setItem(key: string, value: string): void;
}

const KEY = 'jtm3d.triage.v1';

/** One failure's triage: state plus a free-text note (root cause, ticket, …). */
export interface TriageEntry {
  state: TriageState;
  comment?: string;
  /** ISO time of the last change. */
  updatedAt?: string;
  /** Who made the last change (from JTM; unset for changes made here). */
  by?: string;
}

type Data = Record<string, Record<string, TriageEntry>>;

/** What a local change touched: `comment: ''` means the note was removed. */
export interface TriagePatch {
  state?: TriageState;
  comment?: string;
}

/** `remote`: the change came from the server (another user / other browser). */
export type TriageOrigin = 'local' | 'remote';
type Listener = (runId: string, testCaseId: string, state: TriageState, origin: TriageOrigin) => void;

export class TriageStore {
  private data: Data;
  private readonly listeners = new Set<Listener>();
  private readonly localListeners = new Set<(runId: string, testCaseId: string, patch: TriagePatch) => void>();

  constructor(private readonly storage: KeyValueStorage | undefined = safeLocalStorage()) {
    this.data = load(storage);
  }

  get(runId: string, testCaseId: string): TriageState {
    return this.data[runId]?.[testCaseId]?.state ?? 'NOT_INVESTIGATED';
  }

  comment(runId: string, testCaseId: string): string {
    return this.data[runId]?.[testCaseId]?.comment ?? '';
  }

  entry(runId: string, testCaseId: string): TriageEntry {
    return this.data[runId]?.[testCaseId] ?? { state: 'NOT_INVESTIGATED' };
  }

  set(runId: string, testCaseId: string, state: TriageState): void {
    this.update(runId, testCaseId, { state }, { state });
  }

  /** Stores the note; the state is kept (an empty note removes it). */
  setComment(runId: string, testCaseId: string, comment: string): void {
    const c = comment.trim() ? comment : '';
    this.update(runId, testCaseId, { comment: c || undefined }, { comment: c });
  }

  /**
   * Server state for one test (sync). Fires `onChange` with origin `remote`
   * only if something visible changed; never reaches `onLocalChange`.
   */
  applyRemote(runId: string, testCaseId: string, entry: TriageEntry): void {
    const before = this.entry(runId, testCaseId);
    if (before.state === entry.state && (before.comment ?? '') === (entry.comment ?? '')) return;
    this.write(runId, testCaseId, { ...entry }, 'remote');
  }

  private update(runId: string, testCaseId: string, change: Partial<TriageEntry>, patch: TriagePatch): void {
    this.write(runId, testCaseId, { ...this.entry(runId, testCaseId), ...change, by: undefined, updatedAt: new Date().toISOString() }, 'local');
    this.localListeners.forEach((l) => l(runId, testCaseId, patch));
  }

  private write(runId: string, testCaseId: string, next: TriageEntry, origin: TriageOrigin): void {
    const run = (this.data[runId] ??= {});
    if (!next.comment) delete next.comment;
    // Nothing worth keeping: not investigated and no note
    if (next.state === 'NOT_INVESTIGATED' && !next.comment) delete run[testCaseId];
    else run[testCaseId] = next;
    this.storage?.setItem(KEY, JSON.stringify(this.data));
    this.listeners.forEach((l) => l(runId, testCaseId, next.state, origin));
  }

  /** Sets `state`, or back to NOT_INVESTIGATED if it already is `state`. */
  toggle(runId: string, testCaseId: string, state: Exclude<TriageState, 'NOT_INVESTIGATED'>): TriageState {
    const next = this.get(runId, testCaseId) === state ? 'NOT_INVESTIGATED' : state;
    this.set(runId, testCaseId, next);
    return next;
  }

  /** How many of the given failures are no longer "not investigated". */
  progress(runId: string, failureIds: string[]): { done: number; total: number } {
    return { done: failureIds.filter((id) => this.get(runId, id) !== 'NOT_INVESTIGATED').length, total: failureIds.length };
  }

  /** Any change, local or from the server: refresh views. */
  onChange(l: Listener): void {
    this.listeners.add(l);
  }

  /** Only changes made here, with what they touched: for the sync outbox. */
  onLocalChange(l: (runId: string, testCaseId: string, patch: TriagePatch) => void): void {
    this.localListeners.add(l);
  }
}

/**
 * Next failure to look at: the first one after `current` in route order that
 * is still open; wraps around. Returns undefined when everything is done.
 */
export function nextOpen(route: string[], current: string | undefined, isOpen: (id: string) => boolean): string | undefined {
  if (!route.length) return undefined;
  const start = current ? route.indexOf(current) + 1 : 0; // indexOf -1 → 0
  for (let i = 0; i < route.length; i++) {
    const id = route[(start + i) % route.length];
    if (isOpen(id) && id !== current) return id;
  }
  return current && isOpen(current) ? current : undefined;
}

function load(storage: KeyValueStorage | undefined): Data {
  try {
    const raw = storage?.getItem(KEY);
    const parsed: Record<string, Record<string, TriageEntry | TriageState>> = raw ? JSON.parse(raw) : {};
    // Iteration 4 stored plain state strings: migrate to entries
    const data: Data = {};
    for (const [run, tests] of Object.entries(parsed)) {
      data[run] = {};
      for (const [id, v] of Object.entries(tests)) {
        const e = typeof v === 'string' ? { state: v } : v;
        data[run][id] = { ...e, state: toTriageState(e.state) };
      }
    }
    return data;
  } catch {
    return {};
  }
}

function safeLocalStorage(): KeyValueStorage | undefined {
  try {
    return typeof localStorage === 'undefined' ? undefined : localStorage;
  } catch {
    return undefined;
  }
}
