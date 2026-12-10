/**
 * Minimal 2D collision for a first-person walker.
 *
 * The facility is built from axis-aligned walls and props, and the player
 * never jumps, so collision is solved on the floor plane (XZ):
 * the player is a circle, every obstacle an axis-aligned rectangle.
 * This is far cheaper and more predictable than a physics engine and gives
 * natural sliding along walls. Pure TypeScript, no three.js dependency,
 * so it is unit-testable.
 */

export interface Rect {
  minX: number;
  minZ: number;
  maxX: number;
  maxZ: number;
  /** Disabled rects (e.g. open doors) are ignored. Default: enabled. */
  enabled?: boolean;
}

export interface Vec2 {
  x: number;
  z: number;
}

const RESOLVE_ITERATIONS = 3;

export class CollisionWorld {
  private readonly rects: Rect[] = [];

  /** Adds a rect and returns it; toggle `enabled` on the returned object later. */
  add(rect: Rect): Rect {
    this.rects.push(rect);
    return rect;
  }

  /** Adds a rectangle given by centre and full size. */
  addBox(cx: number, cz: number, sizeX: number, sizeZ: number): Rect {
    return this.add({
      minX: cx - sizeX / 2,
      maxX: cx + sizeX / 2,
      minZ: cz - sizeZ / 2,
      maxZ: cz + sizeZ / 2,
    });
  }

  get count(): number {
    return this.rects.length;
  }

  /**
   * Moves a circle of the given radius from `from` by `delta` and returns
   * the resolved position. Large moves are sub-stepped so the circle cannot
   * tunnel through thin walls.
   */
  move(from: Vec2, delta: Vec2, radius: number): Vec2 {
    const dist = Math.hypot(delta.x, delta.z);
    const maxStep = radius * 0.5;
    const steps = Math.max(1, Math.ceil(dist / maxStep));
    const sx = delta.x / steps;
    const sz = delta.z / steps;

    const p = { x: from.x, z: from.z };
    for (let i = 0; i < steps; i++) {
      p.x += sx;
      p.z += sz;
      this.resolve(p, radius);
    }
    return p;
  }

  /** Pushes the circle out of every overlapping rectangle. */
  private resolve(p: Vec2, radius: number): void {
    for (let iter = 0; iter < RESOLVE_ITERATIONS; iter++) {
      let moved = false;
      for (const r of this.rects) {
        if (r.enabled === false) continue;
        const cx = clamp(p.x, r.minX, r.maxX);
        const cz = clamp(p.z, r.minZ, r.maxZ);
        const dx = p.x - cx;
        const dz = p.z - cz;
        const d2 = dx * dx + dz * dz;
        if (d2 >= radius * radius) continue;

        if (d2 > 1e-12) {
          // Centre outside the rect: push along the contact normal.
          const d = Math.sqrt(d2);
          const push = radius - d;
          p.x += (dx / d) * push;
          p.z += (dz / d) * push;
        } else {
          // Centre inside the rect (should not happen with sub-stepping):
          // leave via the nearest edge.
          const left = p.x - r.minX;
          const right = r.maxX - p.x;
          const top = p.z - r.minZ;
          const bottom = r.maxZ - p.z;
          const m = Math.min(left, right, top, bottom);
          if (m === left) p.x = r.minX - radius;
          else if (m === right) p.x = r.maxX + radius;
          else if (m === top) p.z = r.minZ - radius;
          else p.z = r.maxZ + radius;
        }
        moved = true;
      }
      if (!moved) return;
    }
  }
}

function clamp(v: number, min: number, max: number): number {
  return v < min ? min : v > max ? max : v;
}
