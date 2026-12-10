import { countResults, isFailure, type RunCounts, type TestCaseResult } from '../data/model';

/**
 * Pure layout planning for a test run facility (no three.js, unit tested).
 *
 *                 ┌─────┐
 *        ┌────────┤     ├────────┐
 *        │ sector │  s  │ sector │   sectors (one per group) on both sides of
 *        ├────────┤  p  ├────────┤   the spine, the most failures closest to
 *        │ sector │  i  │ sector │   the hub; each sector: aisle with failure
 *        └────────┤  n  ├────────┘   stations on both sides, console + LED rack
 *                 │  e  │            (all results) at the far end
 *          ┌──────┘     └──────┐
 *          │    CENTRAL HUB    │
 *          └───────[◊]─────────┘
 */

export interface Rect2 {
  minX: number;
  maxX: number;
  minZ: number;
  maxZ: number;
}

export interface Place {
  x: number;
  z: number;
  /** Y rotation of the object; its front (local +Z) then points along `facing`. */
  rotY: number;
  facing: { x: number; z: number };
}

export interface SectorPlan {
  group: string;
  /** +1 east of the spine, -1 west. */
  side: 1 | -1;
  rect: Rect2;
  /** Centre z of the aisle and of the door in the spine wall. */
  aisleZ: number;
  results: TestCaseResult[];
  counts: RunCounts;
  stations: Array<{ result: TestCaseResult; place: Place }>;
  /** Failures beyond MAX_STATIONS: reachable through the sector console. */
  overflow: TestCaseResult[];
  console: Place;
  /** LED rack on the end wall, facing back into the sector. */
  rack: Place;
}

export interface RunLayout {
  hub: Rect2;
  spine: Rect2;
  sectors: SectorPlan[];
}

export const HUB: Rect2 = { minX: -7, maxX: 7, minZ: -7, maxZ: 7 };
export const SPINE_HALF = 2;
export const SECTOR_W = 8; // along the spine
export const MAX_STATIONS = 24;
const SECTOR_GAP = 0.4;
const FIRST_STATION = 3.2; // from the spine wall
const STATION_PITCH = 2.4;
const END_ZONE = 4.6; // console + rack
const ROW_OFFSET = 2.6; // station rows from the aisle centre
const MIN_DEPTH = 11;

/** Groups results into sectors and places everything. Deterministic. */
export function planRunLayout(results: TestCaseResult[]): RunLayout {
  const groups = new Map<string, TestCaseResult[]>();
  for (const r of results) groups.set(r.group, [...(groups.get(r.group) ?? []), r]);

  const ordered = [...groups.entries()]
    .map(([group, rs]) => ({ group, results: rs, counts: countResults(rs) }))
    .sort((a, b) => b.counts.failed - a.counts.failed || a.group.localeCompare(b.group));

  // Next free z (going north) per side; start just north of the hub wall.
  const cursor = { 1: HUB.minZ - SECTOR_GAP, [-1]: HUB.minZ - SECTOR_GAP } as Record<1 | -1, number>;
  const sectors: SectorPlan[] = ordered.map(({ group, results: rs, counts }) => {
    // Fill the side whose next slot is closer to the hub.
    const side: 1 | -1 = cursor[1] >= cursor[-1] ? 1 : -1;
    const failures = rs.filter(isFailure);
    const placed = failures.slice(0, MAX_STATIONS);
    const perSide = Math.ceil(placed.length / 2);
    const depth = Math.max(MIN_DEPTH, FIRST_STATION + perSide * STATION_PITCH + END_ZONE);

    const maxZ = cursor[side];
    const minZ = maxZ - SECTOR_W;
    cursor[side] = minZ - SECTOR_GAP;
    const rect: Rect2 =
      side === 1
        ? { minX: SPINE_HALF, maxX: SPINE_HALF + depth, minZ, maxZ }
        : { minX: -SPINE_HALF - depth, maxX: -SPINE_HALF, minZ, maxZ };
    const aisleZ = (minZ + maxZ) / 2;
    const doorX = side * SPINE_HALF;
    const endX = side === 1 ? rect.maxX : rect.minX;

    const stations = placed.map((result, i) => {
      const k = Math.floor(i / 2);
      const north = i % 2 === 0;
      const x = doorX + side * (FIRST_STATION + k * STATION_PITCH);
      const z = north ? aisleZ - ROW_OFFSET : aisleZ + ROW_OFFSET;
      return { result, place: north ? place(x, z, 0, 1) : place(x, z, 0, -1) };
    });

    return {
      group,
      side,
      rect,
      aisleZ,
      results: rs,
      counts,
      stations,
      overflow: failures.slice(MAX_STATIONS),
      // Console faces back towards the door, i.e. along -side on X.
      console: place(endX - side * 2.2, aisleZ, -side, 0),
      rack: place(endX - side * 0.17, aisleZ, -side, 0),
    };
  });

  const north = Math.min(HUB.minZ - 6, ...sectors.map((s) => s.rect.minZ - 1));
  return {
    hub: HUB,
    spine: { minX: -SPINE_HALF, maxX: SPINE_HALF, minZ: north, maxZ: HUB.minZ },
    sectors,
  };
}

/**
 * Walking order for "next failure" (N): sectors as placed (most failures, so
 * nearest, first), inside a sector along the aisle from the door, then the
 * failures that only live in the sector list.
 */
export function failureRoute(layout: RunLayout): string[] {
  return layout.sectors.flatMap((s) => [...s.stations.map((st) => st.result.testCaseId), ...s.overflow.map((r) => r.testCaseId)]);
}

/** A place whose front points along (fx, fz) (axis aligned). */
function place(x: number, z: number, fx: number, fz: number): Place {
  // rotation.y = θ maps local +Z to (sin θ, cos θ)
  return { x, z, rotY: Math.atan2(fx, fz), facing: { x: fx, z: fz } };
}

/** Where to stand (and look) to use something placed at `p`. */
export function standIn(p: Place, distance = 1.25): { x: number; z: number; yaw: number } {
  // The player looks along (-sin yaw, -cos yaw); we want to look at -facing.
  return { x: p.x + p.facing.x * distance, z: p.z + p.facing.z * distance, yaw: Math.atan2(p.facing.x, p.facing.z) };
}

export function overlaps(a: Rect2, b: Rect2): boolean {
  return a.minX < b.maxX && b.minX < a.maxX && a.minZ < b.maxZ && b.minZ < a.maxZ;
}

export interface Point {
  x: number;
  z: number;
}

const HUB_INNER_Z = HUB.minZ + 1.5; // just inside the hub, in front of its north door

/**
 * Walkable polyline from `from` to `to` through the rooms: out of a sector
 * along its aisle and door, along the spine, in through the target door.
 * Used for the camera fly-over (N / map / H). Points only change one axis
 * between rooms, so the path never cuts through walls.
 */
export function travelPath(layout: RunLayout, from: Point, to: Point): Point[] {
  const sectorAt = (p: Point) =>
    layout.sectors.find((s) => p.x >= s.rect.minX && p.x <= s.rect.maxX && p.z >= s.rect.minZ && p.z <= s.rect.maxZ);
  const inHub = (p: Point) => p.z >= HUB.minZ && p.x >= HUB.minX && p.x <= HUB.maxX && p.z <= HUB.maxZ;
  const fs = sectorAt(from);
  const ts = sectorAt(to);
  const pts: Point[] = [from];

  if (fs && fs === ts) {
    pts.push({ x: from.x, z: fs.aisleZ }, { x: to.x, z: fs.aisleZ });
  } else {
    // Leave the current room to the spine centre line
    if (fs) pts.push({ x: from.x, z: fs.aisleZ }, { x: 0, z: fs.aisleZ });
    else if (inHub(from)) pts.push({ x: 0, z: HUB_INNER_Z });
    else pts.push({ x: 0, z: from.z });
    // Enter the target room
    if (ts) pts.push({ x: 0, z: ts.aisleZ }, { x: to.x, z: ts.aisleZ });
    else if (inHub(to)) pts.push({ x: 0, z: HUB_INNER_Z });
    else pts.push({ x: 0, z: to.z });
  }
  pts.push(to);
  // Drop points that do not add anything; start and target always stay
  const out: Point[] = [pts[0]];
  for (let i = 1; i < pts.length; i++) {
    const p = pts[i];
    const last = out[out.length - 1];
    const close = Math.hypot(p.x - last.x, p.z - last.z) <= 0.05;
    if (!close) out.push(p);
    else if (i === pts.length - 1) {
      if (out.length > 1) out[out.length - 1] = p;
      else out.push(p);
    }
  }
  return out;
}
