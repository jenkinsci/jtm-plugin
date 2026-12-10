import { describe, expect, it, vi } from 'vitest';
import { displayGroups, JtmDataSource } from './DataSource';

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });

describe('JtmDataSource', () => {
  it('lists runs from GET runs/json', async () => {
    const fetchFn = vi.fn(async (_url: string) => json({ runs: [
      { id: 'R1', name: 'Nightly', jobName: 'shop/nightly', buildNumber: 88, status: 'FAILED', startedAt: '2026-12-04T03:00:00Z',
        counts: { total: 3, passed: 1, failed: 2, skipped: 0, pending: 0 } },
      { id: 'R2', name: null, jobName: null, status: null, startedAt: null },
    ] }));
    const runs = await new JtmDataSource('/jenkins/jtm/', fetchFn as unknown as typeof fetch).listRuns();
    expect(String(fetchFn.mock.calls[0][0])).toBe('/jenkins/jtm/runs/json?limit=200');
    expect(runs[0]).toMatchObject({ id: 'R1', buildNumber: 88, status: 'FAILED', counts: { total: 3, failed: 2 } });
    // Missing values get safe defaults instead of breaking the archive
    expect(runs[1]).toMatchObject({ id: 'R2', name: 'R2', jobName: '—', status: 'RUNNING', counts: { total: 0 } });
  });

  it('maps a run with results to the facility model', async () => {
    const fetchFn = vi.fn(async (_url: string) => json({
      id: 'RUN 1', name: 'Nightly', jobName: 'shop/nightly', buildNumber: 88, status: 'FAILED', startedAt: '2026-12-04T03:00:00Z',
      results: [
        { testCaseId: 'TC-1', title: 'payWithCard', group: 'com.shop.pay.CheckoutTest', status: 'FAILED', durationMs: 1200,
          errorMessage: 'boom', stackTrace: null, history: [{ buildNumber: 87, status: 'PASSED' }] },
        { testCaseId: 'TC-2', title: null, group: null, status: 'SKIPPED', comment: 'skipped', history: [] },
      ],
    }));
    const run = await new JtmDataSource('/jenkins/jtm', fetchFn as unknown as typeof fetch).loadRun('RUN 1');
    expect(String(fetchFn.mock.calls[0][0])).toBe('/jenkins/jtm/runs/RUN%201/json');
    expect(run.results[0]).toEqual({
      testCaseId: 'TC-1', name: 'payWithCard', group: 'CheckoutTest', status: 'FAILED', durationMs: 1200,
      errorMessage: 'boom', stackTrace: undefined, attachmentUrl: undefined, log: undefined,
      history: [{ buildNumber: 87, status: 'PASSED' }],
    });
    expect(run.results[1]).toMatchObject({ name: 'TC-2', group: 'Tests', status: 'SKIPPED', log: undefined, history: undefined });
  });

  it('maps test output and JUnit-import attachments to log and screenshots', async () => {
    const fetchFn = vi.fn(async (_url: string) => json({
      id: 'R', jobName: 'shop/e2e', buildNumber: 5, status: 'FAILED', startedAt: '2026-12-04T03:00:00Z',
      results: [{ testCaseId: 'TC-9', title: 'checkout', group: 'cart.spec.ts', status: 'FAILED', comment: 'imported',
        systemOut: 'step 1\nstep 2', systemErr: 'warn: slow',
        attachments: [
          { name: 'test-failed-1.png', url: 'runs/R/attachment/TC-9/0-test-failed-1.png', type: 'image' },
          { name: 'server.log', url: 'runs/R/attachment/TC-9/1-server.log', type: 'log' },
        ] }],
    }));
    const [r] = (await new JtmDataSource('/jenkins/jtm', fetchFn as unknown as typeof fetch).loadRun('R')).results;
    expect(r.log).toBe('step 1\nstep 2\n--- stderr ---\nwarn: slow');
    expect(r.attachments).toEqual([
      { name: 'test-failed-1.png', url: '/jenkins/jtm/runs/R/attachment/TC-9/0-test-failed-1.png', type: 'image' },
      { name: 'server.log', url: '/jenkins/jtm/runs/R/attachment/TC-9/1-server.log', type: 'log' },
    ]);
  });

  it('reports HTTP errors (e.g. missing login)', async () => {
    const fetchFn = vi.fn(async () => new Response('Forbidden', { status: 403, statusText: 'Forbidden' }));
    await expect(new JtmDataSource('/jenkins/jtm', fetchFn as unknown as typeof fetch).listRuns()).rejects.toThrow('403');
  });
});

describe('displayGroups', () => {
  it('shows simple class names, full names only when they clash', () => {
    const m = displayGroups(['com.a.CheckoutTest', 'com.a.LoginTest', 'com.b.LoginTest', 'Authentication', 'com.a.CheckoutTest']);
    expect(m.get('com.a.CheckoutTest')).toBe('CheckoutTest');
    expect(m.get('com.a.LoginTest')).toBe('com.a.LoginTest');
    expect(m.get('com.b.LoginTest')).toBe('com.b.LoginTest');
    expect(m.get('Authentication')).toBe('Authentication');
  });
  it('keeps file names like checkout.spec.ts', () => {
    expect([...displayGroups(['checkout.spec.ts', 'com.shop.LoginApiTest']).values()]).toEqual(['checkout.spec.ts', 'LoginApiTest']);
  });

  it('keeps names with spaces or dots in prose as they are', () => {
    expect(displayGroups(['UI Testing', 'v1.2 smoke']).get('v1.2 smoke')).toBe('v1.2 smoke');
  });
});
