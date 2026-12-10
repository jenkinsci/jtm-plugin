import { describe, expect, it } from 'vitest';
import { CollisionWorld } from './CollisionWorld';

const R = 0.35;

function worldWithWallAtX5(): CollisionWorld {
  const w = new CollisionWorld();
  // Thin wall: x 5.0..5.2, spanning z -10..10
  w.add({ minX: 5, maxX: 5.2, minZ: -10, maxZ: 10 });
  return w;
}

describe('CollisionWorld', () => {
  it('moves freely when nothing is in the way', () => {
    const p = new CollisionWorld().move({ x: 0, z: 0 }, { x: 1, z: -2 }, R);
    expect(p.x).toBeCloseTo(1);
    expect(p.z).toBeCloseTo(-2);
  });

  it('stops the player in front of a wall', () => {
    const p = worldWithWallAtX5().move({ x: 0, z: 0 }, { x: 10, z: 0 }, R);
    expect(p.x).toBeCloseTo(5 - R, 5);
  });

  it('slides along a wall when moving diagonally into it', () => {
    const p = worldWithWallAtX5().move({ x: 4, z: 0 }, { x: 2, z: 2 }, R);
    expect(p.x).toBeCloseTo(5 - R, 5);
    expect(p.z).toBeCloseTo(2, 5);
  });

  it('does not tunnel through a thin wall at high speed', () => {
    const p = worldWithWallAtX5().move({ x: 4.5, z: 0 }, { x: 50, z: 0 }, R);
    expect(p.x).toBeLessThan(5);
  });

  it('lets the player pass through a doorway between two wall segments', () => {
    const w = new CollisionWorld();
    // Wall along z = -7 with a 2.4 m gap around x = 0
    w.add({ minX: -10, maxX: -1.2, minZ: -7.1, maxZ: -6.9 });
    w.add({ minX: 1.2, maxX: 10, minZ: -7.1, maxZ: -6.9 });
    const p = w.move({ x: 0, z: 0 }, { x: 0, z: -10 }, R);
    expect(p.z).toBeCloseTo(-10);
  });

  it('pushes out around a corner instead of snagging', () => {
    const w = new CollisionWorld();
    w.addBox(0, 0, 1, 1); // box x/z -0.5..0.5
    const p = w.move({ x: -2, z: 0.6 }, { x: 4, z: 0 }, R);
    // Should glide past the box's edge and come out on the other side
    expect(p.x).toBeGreaterThan(1.5);
    expect(p.z).toBeGreaterThanOrEqual(0.5 + R - 1e-6);
  });

  it('ignores disabled rects (open doors) and blocks again when re-enabled', () => {
    const w = new CollisionWorld();
    const door = w.add({ minX: -1.2, maxX: 1.2, minZ: -0.1, maxZ: 0.1 });
    door.enabled = false;
    expect(w.move({ x: 0, z: 2 }, { x: 0, z: -4 }, R).z).toBeCloseTo(-2);
    door.enabled = true;
    expect(w.move({ x: 0, z: 2 }, { x: 0, z: -4 }, R).z).toBeCloseTo(0.1 + R, 5);
  });
});
