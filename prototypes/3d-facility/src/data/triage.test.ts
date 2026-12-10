import { describe, expect, it } from 'vitest';
import { nextOpen, TriageStore, type KeyValueStorage } from './triage';

function memory(): KeyValueStorage & { raw: Map<string, string> } {
  const raw = new Map<string, string>();
  return { raw, getItem: (k) => raw.get(k) ?? null, setItem: (k, v) => void raw.set(k, v) };
}

describe('TriageStore', () => {
  it('defaults to NOT_INVESTIGATED and keeps runs apart', () => {
    const s = new TriageStore(memory());
    s.set('run-1', 'TC-1', 'INVESTIGATED');
    expect(s.get('run-1', 'TC-1')).toBe('INVESTIGATED');
    expect(s.get('run-2', 'TC-1')).toBe('NOT_INVESTIGATED');
    expect(s.get('run-1', 'TC-2')).toBe('NOT_INVESTIGATED');
  });

  it('persists and reloads', () => {
    const mem = memory();
    new TriageStore(mem).set('r', 'TC-1', 'INVESTIGATED');
    expect(new TriageStore(mem).get('r', 'TC-1')).toBe('INVESTIGATED');
  });

  it('reads the old state RESOLVED as investigated', () => {
    const mem = memory();
    mem.raw.set('jtm3d.triage.v1', JSON.stringify({ r: { a: { state: 'RESOLVED', comment: 'fixed' }, b: 'RESOLVED' } }));
    const s = new TriageStore(mem);
    expect(s.entry('r', 'a')).toMatchObject({ state: 'INVESTIGATED', comment: 'fixed' });
    expect(s.get('r', 'b')).toBe('INVESTIGATED');
  });

  it('toggle sets and clears a state', () => {
    const s = new TriageStore(memory());
    expect(s.toggle('r', 'a', 'INVESTIGATED')).toBe('INVESTIGATED');
    expect(s.toggle('r', 'a', 'INVESTIGATED')).toBe('NOT_INVESTIGATED');
  });

  it('counts progress over the given failures only', () => {
    const s = new TriageStore(memory());
    s.set('r', 'a', 'INVESTIGATED');
    s.set('r', 'b', 'INVESTIGATED');
    s.set('r', 'zzz', 'INVESTIGATED'); // not a failure of this list
    expect(s.progress('r', ['a', 'b', 'c'])).toEqual({ done: 2, total: 3 });
  });

  it('survives corrupt storage', () => {
    const mem = memory();
    mem.raw.set('jtm3d.triage.v1', '{not json');
    expect(new TriageStore(mem).get('r', 'a')).toBe('NOT_INVESTIGATED');
  });

  it('stores a comment next to the state, independent of it', () => {
    const mem = memory();
    const s = new TriageStore(mem);
    s.set('r', 'a', 'INVESTIGATED');
    s.setComment('r', 'a', 'Root cause: PSP sandbox returned 503');
    s.toggle('r', 'a', 'INVESTIGATED');
    const re = new TriageStore(mem);
    expect(re.get('r', 'a')).toBe('NOT_INVESTIGATED');
    expect(re.comment('r', 'a')).toBe('Root cause: PSP sandbox returned 503');
    expect(re.entry('r', 'a').updatedAt).toMatch(/^\d{4}-/);
  });

  it('keeps the comment when the state is reset, drops empty entries', () => {
    const s = new TriageStore(memory());
    s.setComment('r', 'a', 'note');
    s.set('r', 'a', 'NOT_INVESTIGATED');
    expect(s.comment('r', 'a')).toBe('note');
    s.setComment('r', 'a', '   ');
    expect(s.entry('r', 'a')).toEqual({ state: 'NOT_INVESTIGATED' });
  });

  it('reads the iteration-4 format (plain state strings)', () => {
    const mem = memory();
    mem.raw.set('jtm3d.triage.v1', JSON.stringify({ r: { a: 'INVESTIGATED' } }));
    const s = new TriageStore(mem);
    expect(s.get('r', 'a')).toBe('INVESTIGATED');
    expect(s.comment('r', 'a')).toBe('');
  });

  it('notifies listeners', () => {
    const s = new TriageStore(memory());
    const seen: string[] = [];
    s.onChange((run, id, st) => seen.push(`${run}/${id}=${st}`));
    s.set('r', 'a', 'INVESTIGATED');
    expect(seen).toEqual(['r/a=INVESTIGATED']);
  });
});

describe('nextOpen', () => {
  const route = ['a', 'b', 'c', 'd'];
  const openExcept = (...done: string[]) => (id: string) => !done.includes(id);

  it('starts at the beginning without a current item', () => {
    expect(nextOpen(route, undefined, openExcept())).toBe('a');
  });
  it('goes to the next open item after the current one and skips done ones', () => {
    expect(nextOpen(route, 'a', openExcept('b'))).toBe('c');
  });
  it('wraps around', () => {
    expect(nextOpen(route, 'd', openExcept())).toBe('a');
  });
  it('does not return the current item while others are open', () => {
    expect(nextOpen(route, 'b', openExcept('a', 'c', 'd'))).toBe('b');
    expect(nextOpen(route, 'b', openExcept('a', 'd'))).toBe('c');
  });
  it('returns undefined when everything is done', () => {
    expect(nextOpen(route, 'b', openExcept(...route))).toBeUndefined();
    expect(nextOpen([], undefined, openExcept())).toBeUndefined();
  });
});
