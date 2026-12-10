import { toTriageState, type TriageState } from './model';
import type { KeyValueStorage, TriageEntry, TriagePatch, TriageStore } from './triage';

/** One result's analysis as JTM returns it (GET runs/{id}/triage, POST setTriage). */
export interface RemoteTriage {
  testCaseId: string;
  /** Older plugin versions may still send "RESOLVED" (see toTriageState). */
  triageState: TriageState | 'RESOLVED';
  triageNote?: string | null;
  triageBy?: string | null;
  triageAt?: string | null;
}

/** Server side of the triage. `HttpError` with a status for answers that must not be retried. */
export interface TriageBackend {
  load(runId: string): Promise<RemoteTriage[]>;
  save(runId: string, testCaseId: string, patch: TriagePatch): Promise<RemoteTriage>;
}

export class HttpError extends Error {
  constructor(readonly status: number, message: string) {
    super(message);
  }
}

type FetchFn = typeof fetch;

/**
 * JTM endpoints of the run detail page. `base` is the JTM root, e.g.
 * `/jenkins/jtm` (same origin, see the Vite proxy in the README). A CSRF crumb
 * is fetched once if Jenkins issues one; with an API token none is needed.
 */
export class JtmTriageBackend implements TriageBackend {
  private crumb?: Promise<Record<string, string>>;

  constructor(private readonly base: string, private readonly fetchFn: FetchFn = (...a) => fetch(...a)) {
    this.base = base.replace(/\/+$/, '');
  }

  async load(runId: string): Promise<RemoteTriage[]> {
    const res = await this.fetchFn(`${this.runUrl(runId)}/triage`, { headers: { Accept: 'application/json' }, cache: 'no-store' });
    await check(res);
    return ((await res.json()) as { results: RemoteTriage[] }).results;
  }

  async save(runId: string, testCaseId: string, patch: TriagePatch): Promise<RemoteTriage> {
    const body = new URLSearchParams({ testCaseId });
    if (patch.state) body.set('triageState', patch.state);
    if (patch.comment !== undefined) body.set('triageNote', patch.comment);
    const post = async () => this.fetchFn(`${this.runUrl(runId)}/setTriage`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/x-www-form-urlencoded',
        'X-Requested-With': 'XMLHttpRequest',
        ...(await this.crumbHeader()),
      },
      body: body.toString(),
    });
    let res = await post();
    if (res.status === 403 && this.crumb) {
      // Crumbs are bound to the session: get a fresh one once
      this.crumb = undefined;
      res = await post();
    }
    await check(res);
    return (await res.json()) as RemoteTriage;
  }

  private runUrl(runId: string): string {
    return `${this.base}/runs/${encodeURIComponent(runId)}`;
  }

  private crumbHeader(): Promise<Record<string, string>> {
    this.crumb ??= (async () => {
      const root = this.base.replace(/\/jtm$/, '');
      try {
        const res = await this.fetchFn(`${root}/crumbIssuer/api/json`, { headers: { Accept: 'application/json' } });
        if (!res.ok) return {}; // no crumb issuer (or API token auth)
        const c = (await res.json()) as { crumbRequestField: string; crumb: string };
        return { [c.crumbRequestField]: c.crumb };
      } catch {
        this.crumb = undefined; // offline: try again next time
        return {};
      }
    })();
    return this.crumb;
  }
}

async function check(res: Response): Promise<void> {
  if (!res.ok) throw new HttpError(res.status, `${res.status} ${res.statusText}`.trim());
}

/** For the HUD: `pending` = local changes not on the server yet. */
export interface SyncStatus {
  kind: 'synced' | 'syncing' | 'offline' | 'error';
  pending: number;
  message?: string;
}

const OUTBOX_KEY = 'jtm3d.triage.outbox.v1';
const RETRY_MS = [2000, 5000, 15000, 30000, 60000];

interface OutboxItem {
  runId: string;
  /** JTM run id, fixed when queued (the mapping may be unknown after a reload). */
  remoteRunId: string;
  testCaseId: string;
  patch: TriagePatch;
  /** Bumped on every merge: a save only clears the item if nothing changed meanwhile. */
  rev: number;
}

/**
 * Keeps a TriageStore in step with JTM. Local changes go to an outbox
 * (persisted, so they survive offline phases and reloads) and are sent in
 * order; the server state is pulled on `pull()` and applied unless the same
 * test still has unsent local changes. The server is the source of truth.
 */
export class TriageSync {
  private outbox: OutboxItem[];
  private flushing?: Promise<void>;
  private retry = 0;
  private retryTimer?: ReturnType<typeof setTimeout>;
  private status: SyncStatus = { kind: 'synced', pending: 0 };
  private readonly listeners = new Set<(s: SyncStatus) => void>();

  constructor(
    private readonly store: TriageStore,
    private readonly backend: TriageBackend,
    /** Local run id → JTM run id. */
    private readonly remoteId: (runId: string) => string = (id) => id,
    private readonly storage?: KeyValueStorage,
  ) {
    this.outbox = loadOutbox(storage);
    store.onLocalChange((runId, testCaseId, patch) => this.enqueue(runId, testCaseId, patch));
    this.setStatus({ kind: this.outbox.length ? 'offline' : 'synced', pending: this.outbox.length });
  }

  get current(): SyncStatus {
    return this.status;
  }

  onStatus(l: (s: SyncStatus) => void): void {
    this.listeners.add(l);
  }

  /** Fetches the server state of a run and applies it (sends pending changes first). */
  async pull(runId: string): Promise<void> {
    await this.flush();
    let remote: RemoteTriage[];
    try {
      remote = await this.backend.load(this.remoteId(runId));
    } catch (e) {
      this.failed(e);
      return;
    }
    for (const r of remote) {
      if (this.outbox.some((o) => o.runId === runId && o.testCaseId === r.testCaseId)) continue;
      const local = this.store.entry(runId, r.testCaseId);
      const remoteEmpty = r.triageState === 'NOT_INVESTIGATED' && !r.triageNote && !r.triageAt;
      if (remoteEmpty && (local.state !== 'NOT_INVESTIGATED' || local.comment)) {
        // Analysed here before JTM was connected: hand it to the server instead of losing it
        this.enqueue(runId, r.testCaseId, { state: local.state, comment: local.comment ?? '' });
        continue;
      }
      this.store.applyRemote(runId, r.testCaseId, toEntry(r));
    }
    if (!this.outbox.length) this.setStatus({ kind: 'synced', pending: 0 });
  }

  /** Sends the outbox in order; resolves when it is empty or sending failed. */
  flush(): Promise<void> {
    this.flushing ??= this.drain().finally(() => (this.flushing = undefined));
    return this.flushing;
  }

  private enqueue(runId: string, testCaseId: string, patch: TriagePatch): void {
    const item = this.outbox.find((o) => o.runId === runId && o.testCaseId === testCaseId);
    if (item) {
      item.patch = { ...item.patch, ...patch };
      item.rev++;
    } else this.outbox.push({ runId, remoteRunId: this.remoteId(runId), testCaseId, patch: { ...patch }, rev: 0 });
    this.persist();
    clearTimeout(this.retryTimer);
    this.retry = 0;
    void this.flush();
  }

  private async drain(): Promise<void> {
    let refused: string | undefined;
    while (this.outbox.length) {
      const item = this.outbox[0];
      const rev = item.rev;
      this.setStatus({ kind: 'syncing', pending: this.outbox.length });
      try {
        await this.backend.save(item.remoteRunId ?? this.remoteId(item.runId), item.testCaseId, item.patch);
      } catch (e) {
        if (e instanceof HttpError && e.status >= 400 && e.status < 500 && e.status !== 408 && e.status !== 429) {
          // The server refuses this change (unknown run/test, no permission): keep it local only
          this.outbox.shift();
          this.persist();
          refused = `${item.testCaseId}: ${e.message}`;
          continue;
        }
        this.failed(e);
        this.retryTimer = setTimeout(() => void this.flush(), RETRY_MS[Math.min(this.retry++, RETRY_MS.length - 1)]);
        return;
      }
      this.retry = 0;
      // Typed further while saving: send the newer state next round
      if (item.rev === rev) this.outbox.shift();
      this.persist();
    }
    this.setStatus(refused ? { kind: 'error', pending: 0, message: refused } : { kind: 'synced', pending: 0 });
  }

  private failed(e: unknown): void {
    const message = e instanceof Error ? e.message : String(e);
    this.setStatus({ kind: 'offline', pending: this.outbox.length, message });
  }

  private persist(): void {
    this.storage?.setItem(OUTBOX_KEY, JSON.stringify(this.outbox));
  }

  private setStatus(s: SyncStatus): void {
    this.status = s;
    this.listeners.forEach((l) => l(s));
  }
}

function toEntry(r: RemoteTriage): TriageEntry {
  const e: TriageEntry = { state: toTriageState(r.triageState) };
  if (r.triageNote) e.comment = r.triageNote;
  if (r.triageAt) e.updatedAt = r.triageAt;
  if (r.triageBy) e.by = r.triageBy;
  return e;
}

function loadOutbox(storage: KeyValueStorage | undefined): OutboxItem[] {
  try {
    const raw = storage?.getItem(OUTBOX_KEY);
    const v = raw ? JSON.parse(raw) : [];
    return Array.isArray(v) ? v : [];
  } catch {
    return [];
  }
}
