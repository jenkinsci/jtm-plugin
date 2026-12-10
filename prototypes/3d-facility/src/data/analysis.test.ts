import { describe, expect, it } from 'vitest';
import { distinctErrors, errorSignature, sameErrorClusters, triageReport } from './analysis';
import type { TestCaseResult, TestRun } from './model';
import type { TriageEntry } from './triage';

const fail = (id: string, errorMessage?: string, group = 'G'): TestCaseResult => ({
  testCaseId: id, name: `Cls.${id}`, group, status: 'FAILED', durationMs: 1, errorMessage,
});

const results: TestCaseResult[] = [
  fail('A', '1 expectation failed.\nExpected status code <200> but was <500>.', 'API'),
  fail('B', '1 expectation failed.\n  Expected status code <200> but was <500>.', 'Payment'), // other whitespace
  fail('C', '1 expectation failed.\nExpected status code <200> but was <503>.'),
  fail('D'),
  fail('E'),
  { ...fail('P', '1 expectation failed.\nExpected status code <200> but was <500>.'), status: 'PASSED' },
];

describe('same-error clusters', () => {
  it('normalises whitespace only', () => {
    expect(errorSignature(results[0])).toBe(errorSignature(results[1]));
    expect(errorSignature(results[0])).not.toBe(errorSignature(results[2]));
    expect(errorSignature(results[3])).toBeUndefined();
  });

  it('groups failures with the same error across groups, ignores passed and message-less ones', () => {
    const c = sameErrorClusters(results);
    expect(c.get('A')).toEqual(['A', 'B']);
    expect(c.get('B')).toEqual(['A', 'B']);
    expect(c.has('C')).toBe(false);
    expect(c.has('D')).toBe(false);
    expect(c.has('P')).toBe(false);
  });

  it('counts distinct errors (clusters once, every message-less failure on its own)', () => {
    expect(distinctErrors(results)).toBe(4); // A+B, C, D, E
  });
});

describe('triageReport', () => {
  const run: TestRun = {
    id: 'r', name: 'regression', jobName: 'shop/nightly', buildNumber: 88, branch: 'main', status: 'FAILED',
    startedAt: '2026-12-04T02:00:00Z', results,
  };
  const entries: Record<string, TriageEntry> = {
    A: { state: 'INVESTIGATED', comment: 'PSP sandbox down\n(SHOP-1234)' },
    B: { state: 'INVESTIGATED', comment: 'PSP sandbox down\n(SHOP-1234)' },
    C: { state: 'INVESTIGATED' },
  };
  const report = triageReport(run, (id) => entries[id] ?? { state: 'NOT_INVESTIGATED' }, {
    durationMs: 125_000, now: new Date('2026-12-05T10:30:00Z'),
  });

  it('has a summary line with counts and time', () => {
    expect(report).toContain('## Triage #88 shop/nightly');
    expect(report).toContain('5 failures · 4 distinct errors · 3/5 triaged · analysis time 2 m 5.0 s');
  });

  it('lists each error once with its tests, notes on one line, open errors first', () => {
    expect(report).toContain('### 2× 1 expectation failed. / Expected status code <200> but was <500>.');
    expect(report).toContain('- [x] **A** Cls.A (API) · investigated – PSP sandbox down (SHOP-1234)');
    expect(report).toContain('- [ ] **D** Cls.D (G) · open');
    expect(report.indexOf('**D**')).toBeLessThan(report.indexOf('**A**'));
    expect(report).not.toContain('**P**');
  });
});
