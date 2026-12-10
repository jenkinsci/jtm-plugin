import { describe, expect, it } from 'vitest';
import { Travel } from './Travel';

describe('Travel', () => {
  const path = [{ x: 0, z: 0 }, { x: 0, z: -20 }, { x: 10, z: -20 }];

  it('arrives exactly at the target with the target view direction', () => {
    const t = new Travel(path, 0, 1.2);
    let pose = t.update(0);
    for (let i = 0; i < 200 && !t.done; i++) pose = t.update(1 / 60);
    expect(t.done).toBe(true);
    expect(pose.x).toBeCloseTo(10);
    expect(pose.z).toBeCloseTo(-20);
    expect(pose.yaw).toBeCloseTo(1.2);
  });

  it('keeps the duration short and bounded', () => {
    expect(new Travel(path, 0, 0).duration).toBeLessThanOrEqual(1.5);
    expect(new Travel([{ x: 0, z: 0 }, { x: 0, z: -1 }], 0, 0).duration).toBeGreaterThanOrEqual(0.45);
  });

  it('follows the path (corner point is passed) and can be skipped', () => {
    const t = new Travel(path, 0, 0);
    let nearCorner = false;
    while (!t.done) {
      const p = t.update(1 / 120);
      if (Math.hypot(p.x, p.z + 20) < 0.3) nearCorner = true;
    }
    expect(nearCorner).toBe(true);
    const s = new Travel(path, 0, 0);
    s.finish();
    expect(s.done).toBe(true);
    expect(s.update(0)).toMatchObject({ x: 10, z: -20 });
  });

  it('looks along the path while moving (yaw 0 = towards -Z)', () => {
    const t = new Travel(path, 0, Math.PI);
    const p = t.update(0.2);
    expect(Math.abs(p.yaw)).toBeLessThan(0.3);
  });
});
