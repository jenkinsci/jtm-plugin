import { describe, expect, it } from 'vitest';
import type { TestCaseResult, TestResultStatus } from '../data/model';
import { failureRoute, HUB, MAX_STATIONS, overlaps, planRunLayout, SPINE_HALF, standIn, travelPath, type Point } from './runLayout';

let n = 0;
function r(group: string, status: TestResultStatus): TestCaseResult {
  n++;
  return { testCaseId: `T-${n}`, name: `Cls.m${n}`, group, status, durationMs: 1 };
}
function many(group: string, failed: number, passed: number): TestCaseResult[] {
  return [...Array.from({ length: failed }, () => r(group, 'FAILED')), ...Array.from({ length: passed }, () => r(group, 'PASSED'))];
}

describe('planRunLayout', () => {
  const results = [
    ...many('Payment', 7, 20),
    ...many('Search', 4, 17),
    ...many('UI', 30, 5), // more failures than stations
    ...many('API', 0, 40),
    ...many('DB', 2, 30),
    ...many('Perf', 0, 22),
  ];
  const layout = planRunLayout(results);

  it('creates one sector per group, most failures first', () => {
    expect(layout.sectors.map((s) => s.group)).toEqual(['UI', 'Payment', 'Search', 'DB', 'API', 'Perf']);
  });

  it('places sectors without overlapping each other, the hub or the spine', () => {
    const rects = layout.sectors.map((s) => s.rect);
    rects.forEach((a, i) => {
      expect(overlaps(a, HUB)).toBe(false);
      expect(overlaps(a, layout.spine)).toBe(false);
      rects.slice(i + 1).forEach((b) => expect(overlaps(a, b)).toBe(false));
    });
  });

  it('uses both sides of the spine and keeps the top sectors next to the hub', () => {
    const [first, second] = layout.sectors;
    expect(new Set([first.side, second.side]).size).toBe(2);
    expect(first.rect.maxZ).toBeCloseTo(HUB.minZ - 0.4);
    expect(second.rect.maxZ).toBeCloseTo(HUB.minZ - 0.4);
  });

  it('gives every failure a station, up to the cap; the rest overflow to the console', () => {
    const ui = layout.sectors.find((s) => s.group === 'UI')!;
    expect(ui.stations).toHaveLength(MAX_STATIONS);
    expect(ui.overflow).toHaveLength(30 - MAX_STATIONS);
    const pay = layout.sectors.find((s) => s.group === 'Payment')!;
    expect(pay.stations.map((s) => s.result.status)).toEqual(Array(7).fill('FAILED'));
    expect(layout.sectors.find((s) => s.group === 'API')!.stations).toHaveLength(0);
  });

  it('keeps stations and console inside their sector and apart from each other', () => {
    for (const s of layout.sectors) {
      const pts = [...s.stations.map((st) => st.place), s.console];
      for (const p of pts) {
        expect(p.x).toBeGreaterThan(s.rect.minX + 0.8);
        expect(p.x).toBeLessThan(s.rect.maxX - 0.8);
        expect(p.z).toBeGreaterThan(s.rect.minZ + 0.8);
        expect(p.z).toBeLessThan(s.rect.maxZ - 0.8);
      }
      pts.forEach((a, i) => pts.slice(i + 1).forEach((b) => expect(Math.hypot(a.x - b.x, a.z - b.z)).toBeGreaterThan(1.9)));
    }
  });

  it('stations face the aisle; standing spot is in the aisle looking at the station', () => {
    const s = layout.sectors[0];
    for (const { place } of s.stations) {
      const stand = standIn(place);
      expect(Math.abs(stand.z - s.aisleZ)).toBeLessThan(Math.abs(place.z - s.aisleZ));
      // forward vector of the player points back at the station
      const fx = -Math.sin(stand.yaw);
      const fz = -Math.cos(stand.yaw);
      expect(fx * (place.x - stand.x) + fz * (place.z - stand.z)).toBeGreaterThan(1.2);
    }
  });

  it('extends the spine past the last sector', () => {
    const minZ = Math.min(...layout.sectors.map((s) => s.rect.minZ));
    expect(layout.spine.minZ).toBeLessThan(minZ);
  });

  it('routes through every failure exactly once, sector by sector, along the aisle', () => {
    const route = failureRoute(layout);
    const failures = results.filter((x) => x.status === 'FAILED').map((x) => x.testCaseId);
    expect([...route].sort()).toEqual([...failures].sort());
    // Sector order = layout order (UI first: most failures, next to the hub)
    const groupOf = new Map(results.map((x) => [x.testCaseId, x.group]));
    const groups = route.map((id) => groupOf.get(id)).filter((g, i, a) => g !== a[i - 1]);
    expect(groups).toEqual(layout.sectors.filter((s) => s.counts.failed).map((s) => s.group));
    // Inside a sector: stations by distance from the door, overflow last
    const ui = layout.sectors.find((s) => s.group === 'UI')!;
    const uiRoute = route.filter((id) => groupOf.get(id) === 'UI');
    const dist = uiRoute.slice(0, MAX_STATIONS).map((id) => Math.abs(ui.stations.find((st) => st.result.testCaseId === id)!.place.x));
    expect(dist).toEqual([...dist].sort((a, b) => a - b));
    expect(uiRoute.slice(MAX_STATIONS)).toEqual(ui.overflow.map((x) => x.testCaseId));
  });

  it('travel paths stay inside rooms (hub, spine, sectors) – no flying through walls', () => {
    const inside = (p: Point) =>
      [layout.hub, layout.spine, ...layout.sectors.map((s) => s.rect)].some(
        (r) => p.x >= r.minX - 0.01 && p.x <= r.maxX + 0.01 && p.z >= r.minZ - 0.01 && p.z <= r.maxZ + 0.01,
      );
    const spots: Point[] = [{ x: 0, z: 3.5 }, ...layout.sectors.flatMap((s) => [...s.stations.map((st) => standIn(st.place)), standIn(s.console)])];
    for (const a of spots.slice(0, 12)) {
      for (const b of spots) {
        const path = travelPath(layout, a, b);
        expect(path[0]).toEqual(a);
        expect(path[path.length - 1]).toEqual(b);
        for (let i = 1; i < path.length; i++) {
          const p = path[i - 1];
          const q = path[i];
          for (let t = 0; t <= 1; t += 0.05) expect(inside({ x: p.x + (q.x - p.x) * t, z: p.z + (q.z - p.z) * t })).toBe(true);
          // Crossing between a sector and the spine only through the door (aisle line)
          const crossesWall = Math.sign(Math.abs(p.x) - SPINE_HALF) !== Math.sign(Math.abs(q.x) - SPINE_HALF);
          if (crossesWall) {
            const s = layout.sectors.find((sec) => Math.abs(sec.aisleZ - p.z) < 1e-6);
            expect(s && Math.abs(p.z - q.z) < 1e-6).toBeTruthy();
          }
        }
      }
    }
  });
});
