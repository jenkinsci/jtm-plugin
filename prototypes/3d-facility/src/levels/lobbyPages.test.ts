import { describe, expect, it } from 'vitest';
import { clampPage, GATE_COUNT, pageCount, pageLabel, pageOf, pageRuns } from './lobbyPages';

const runs = (n: number) => Array.from({ length: n }, (_, i) => ({ id: `run-${i + 1}` }));

describe('run archive corridors', () => {
  it('shows five runs per corridor', () => {
    expect(GATE_COUNT).toBe(5);
    expect(pageCount(0)).toBe(1);
    expect(pageCount(5)).toBe(1);
    expect(pageCount(6)).toBe(2);
    expect(pageCount(16)).toBe(4);
  });

  it('puts the next five runs into the next corridor', () => {
    const all = runs(16);
    expect(pageRuns(all, 0).map((r) => r.id)).toEqual(['run-1', 'run-2', 'run-3', 'run-4', 'run-5']);
    expect(pageRuns(all, 1).map((r) => r.id)).toEqual(['run-6', 'run-7', 'run-8', 'run-9', 'run-10']);
    expect(pageRuns(all, 3).map((r) => r.id)).toEqual(['run-16']);
  });

  it('clamps corridors outside the archive', () => {
    expect(clampPage(-1, 16)).toBe(0);
    expect(clampPage(9, 16)).toBe(3);
    expect(clampPage(2, 0)).toBe(0);
    expect(clampPage(Number.NaN, 16)).toBe(0);
    expect(pageRuns(runs(7), 5).map((r) => r.id)).toEqual(['run-6', 'run-7']);
  });

  it('finds the corridor of a run', () => {
    const all = runs(16);
    expect(pageOf(all, 'run-1')).toBe(0);
    expect(pageOf(all, 'run-5')).toBe(0);
    expect(pageOf(all, 'run-6')).toBe(1);
    expect(pageOf(all, 'run-16')).toBe(3);
    expect(pageOf(all, 'gone')).toBeUndefined();
  });

  it('labels the runs of a corridor', () => {
    expect(pageLabel(0, 16)).toBe('runs 1–5');
    expect(pageLabel(1, 16)).toBe('runs 6–10');
    expect(pageLabel(3, 16)).toBe('run 16');
    expect(pageLabel(1, 12)).toBe('runs 6–10');
    expect(pageLabel(2, 12)).toBe('runs 11–12');
    expect(pageLabel(0, 0)).toBe('no runs');
  });
});
