import { describe, expect, it, vi } from 'vitest';
import { TriageStore, type KeyValueStorage, type TriagePatch } from './triage';
import { HttpError, JtmTriageBackend, TriageSync, type RemoteTriage, type TriageBackend } from './triageSync';

function memory(): KeyValueStorage & { raw: Map<string, string> } {
  const raw = new Map<string, string>();
  return { raw, getItem: (k) => raw.get(k) ?? null, setItem: (k, v) => void raw.set(k, v) };
}

/** In-memory JTM: same rules as TestRunService.setTriage. */
class FakeJtm implements TriageBackend {
  rows = new Map<string, RemoteTriage>();
  saves: Array<{ runId: string; id: string; patch: TriagePatch }> = [];
  down = false;
  constructor(ids: string[]) {
    ids.forEach((id) => this.rows.set(id, { testCaseId: id, triageState: 'NOT_INVESTIGATED' }));
  }
  async load(): Promise<RemoteTriage[]> {
    if (this.down) throw new TypeError('Failed to fetch');
    return [...this.rows.values()].map((r) => ({ ...r }));
  }
  async save(runId: string, id: string, patch: TriagePatch): Promise<RemoteTriage> {
    if (this.down) throw new TypeError('Failed to fetch');
    const r = this.rows.get(id);
    if (!r) throw new HttpError(404, 'no such result');
    this.saves.push({ runId, id, patch });
    if (patch.state) r.triageState = patch.state;
    if (patch.comment !== undefined) r.triageNote = patch.comment.trim() ? patch.comment : null;
    r.triageAt = '2026-12-06T10:00:00Z';
    r.triageBy = 'me';
    return { ...r };
  }
}

const settle = () => new Promise((r) => setTimeout(r, 0));

describe('TriageSync', () => {
  it('sends local changes to JTM (state and note separately)', async () => {
    const jtm = new FakeJtm(['A', 'B']);
    const store = new TriageStore(memory());
    const sync = new TriageSync(store, jtm, (id) => `JTM-${id}`, memory());
    store.set('r', 'A', 'INVESTIGATED');
    store.setComment('r', 'A', 'PSP down');
    await sync.flush();
    expect(jtm.rows.get('A')).toMatchObject({ triageState: 'INVESTIGATED', triageNote: 'PSP down' });
    expect(jtm.saves.every((s) => s.runId === 'JTM-r')).toBe(true);
    expect(sync.current).toEqual({ kind: 'synced', pending: 0 });
  });

  it('applies changes of other users on pull, as remote changes', async () => {
    const jtm = new FakeJtm(['A', 'B']);
    const store = new TriageStore(memory());
    const sync = new TriageSync(store, jtm, undefined, memory());
    const seen: string[] = [];
    store.onChange((_r, id, st, origin) => seen.push(`${id}=${st}/${origin}`));
    Object.assign(jtm.rows.get('B')!, { triageState: 'RESOLVED', triageNote: 'fixed in #91', triageBy: 'alice', triageAt: 'x' });
    await sync.pull('r');
    // RESOLVED (older plugin) counts as investigated
    expect(store.entry('r', 'B')).toMatchObject({ state: 'INVESTIGATED', comment: 'fixed in #91', by: 'alice' });
    expect(seen).toEqual(['B=INVESTIGATED/remote']);
    await sync.pull('r'); // unchanged: no event
    expect(seen).toHaveLength(1);
    expect(jtm.saves).toHaveLength(0); // remote changes are not echoed back
  });

  it('keeps changes while offline (also across a reload) and sends them later', async () => {
    vi.useFakeTimers();
    try {
      const jtm = new FakeJtm(['A']);
      jtm.down = true;
      const storeMem = memory();
      const boxMem = memory();
      const store = new TriageStore(storeMem);
      const sync = new TriageSync(store, jtm, undefined, boxMem);
      store.setComment('r', 'A', 'DB locked');
      await vi.runAllTicks();
      await sync.flush();
      expect(sync.current).toMatchObject({ kind: 'offline', pending: 1 });

      // Reload: a new store + sync find the change in the outbox
      const store2 = new TriageStore(storeMem);
      const sync2 = new TriageSync(store2, jtm, undefined, boxMem);
      expect(sync2.current.pending).toBe(1);
      jtm.down = false;
      await sync2.pull('r');
      expect(jtm.rows.get('A')!.triageNote).toBe('DB locked');
      expect(store2.comment('r', 'A')).toBe('DB locked');
      expect(sync2.current).toEqual({ kind: 'synced', pending: 0 });
    } finally {
      vi.useRealTimers();
    }
  });

  it('does not overwrite unsent local changes with older server state', async () => {
    const jtm = new FakeJtm(['A']);
    jtm.down = true;
    const store = new TriageStore(memory());
    const sync = new TriageSync(store, jtm, undefined, memory());
    store.set('r', 'A', 'INVESTIGATED');
    await sync.flush();
    await sync.pull('r'); // fails: nothing applied
    expect(store.get('r', 'A')).toBe('INVESTIGATED');
  });

  it('hands analysis made before JTM was connected to the server', async () => {
    const jtm = new FakeJtm(['A', 'B']);
    const store = new TriageStore(memory());
    store.set('r', 'A', 'INVESTIGATED');
    store.setComment('r', 'A', 'old note');
    const sync = new TriageSync(store, jtm, undefined, memory());
    await sync.pull('r');
    await sync.flush();
    expect(jtm.rows.get('A')).toMatchObject({ triageState: 'INVESTIGATED', triageNote: 'old note' });
    expect(store.comment('r', 'A')).toBe('old note');
  });

  it('drops changes the server refuses and reports them', async () => {
    const jtm = new FakeJtm(['A']);
    const store = new TriageStore(memory());
    const sync = new TriageSync(store, jtm, undefined, memory());
    store.set('r', 'GONE', 'INVESTIGATED');
    store.set('r', 'A', 'INVESTIGATED');
    await sync.flush();
    await settle();
    expect(jtm.rows.get('A')!.triageState).toBe('INVESTIGATED');
    expect(sync.current).toMatchObject({ kind: 'error', pending: 0 });
    expect(sync.current.message).toContain('GONE');
  });

  it('merges quick successive edits of one test into few requests', async () => {
    const jtm = new FakeJtm(['A']);
    const store = new TriageStore(memory());
    const sync = new TriageSync(store, jtm, undefined, memory());
    for (const t of ['P', 'PS', 'PSP', 'PSP down']) store.setComment('r', 'A', t);
    await sync.flush();
    expect(jtm.rows.get('A')!.triageNote).toBe('PSP down');
    expect(jtm.saves.length).toBeLessThanOrEqual(2);
  });
});

describe('JtmTriageBackend', () => {
  const json = (body: unknown, status = 200) =>
    new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });

  it('posts form data with a crumb to the run endpoint', async () => {
    const calls: Array<{ url: string; init?: RequestInit }> = [];
    const fetchFn = vi.fn(async (url: string | URL | Request, init?: RequestInit) => {
      calls.push({ url: String(url), init });
      if (String(url).endsWith('/crumbIssuer/api/json')) return json({ crumbRequestField: 'Jenkins-Crumb', crumb: 'abc' });
      return json({ ok: true, testCaseId: 'TC-1', triageState: 'INVESTIGATED' });
    });
    const b = new JtmTriageBackend('/jenkins/jtm/', fetchFn as typeof fetch);
    await b.save('RUN 1', 'TC-1', { comment: '' });
    const post = calls.find((c) => c.init?.method === 'POST')!;
    expect(post.url).toBe('/jenkins/jtm/runs/RUN%201/setTriage');
    expect(post.init!.body).toBe('testCaseId=TC-1&triageNote=');
    expect((post.init!.headers as Record<string, string>)['Jenkins-Crumb']).toBe('abc');
    expect(calls[0].url).toBe('/jenkins/crumbIssuer/api/json');
  });

  it('works without a crumb issuer and reports HTTP errors with status', async () => {
    const fetchFn = vi.fn(async (url: string | URL | Request) =>
      String(url).includes('crumbIssuer') ? new Response('', { status: 404 }) : new Response('nope', { status: 403 }));
    const b = new JtmTriageBackend('/jenkins/jtm', fetchFn as typeof fetch);
    await expect(b.save('R', 'TC-1', { state: 'INVESTIGATED' })).rejects.toMatchObject({ status: 403 });
  });

  it('loads the results list', async () => {
    const fetchFn = vi.fn(async (_url: string) => json({ runId: 'R', results: [{ testCaseId: 'A', triageState: 'RESOLVED' }] }));
    const b = new JtmTriageBackend('/jenkins/jtm', fetchFn as typeof fetch);
    expect(await b.load('R')).toEqual([{ testCaseId: 'A', triageState: 'RESOLVED' }]);
    expect(String(fetchFn.mock.calls[0][0])).toBe('/jenkins/jtm/runs/R/triage');
  });
});
