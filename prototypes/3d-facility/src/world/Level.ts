import * as THREE from 'three';
import { CollisionWorld, type Rect } from './CollisionWorld';
import { Door } from './Door';
import { materials, sharedMaterials } from './materials';
import { scaleBoxUVs, scalePlaneUVs } from './textures';

export interface Area {
  name: string;
  minX: number;
  maxX: number;
  minZ: number;
  maxZ: number;
}

/** Walk-in zone, e.g. a portal. Fires once per entry. */
export interface Trigger {
  rect: Rect;
  onEnter(): void;
}

export interface Spawn {
  x: number;
  z: number;
  /** 0 looks towards -Z ("north"), π towards +Z. */
  yaw: number;
}

/** A loaded world (run archive lobby or one test run). main.ts swaps these. */
export interface Level {
  readonly title: string;
  readonly root: THREE.Group;
  readonly collision: CollisionWorld;
  /** Everything that blocks the interaction ray. */
  readonly solids: THREE.Object3D[];
  readonly spawn: Spawn;
  areaAt(x: number, z: number): string | undefined;
  /** Animations, doors, triggers. `ahead` also opens doors (fly-over). */
  update(dt: number, px: number, pz: number, ahead?: { x: number; z: number }): void;
  /** Where to stand to use the object with this id (test case id, …), if present. */
  locate(id: string): Spawn | undefined;
  dispose(): void;
}

export const T = 0.3; // wall thickness
export const DOOR_W = 2.4;
export const DOOR_H = 2.8;

export interface DoorwaySpec {
  /** Centre of the opening along the wall (x for walls along X, z for walls along Z). */
  x: number;
  /** Frame material (default: cyan accent). */
  frame?: THREE.Material;
  /** Add a sliding door (default true). */
  door?: boolean;
  width?: number;
}

/**
 * Procedural construction kit shared by all levels: walls with doorways,
 * floors, ceilings with light panels, cove lighting, sliding doors, triggers.
 * Everything is axis aligned so CollisionWorld is exact.
 */
export class LevelBuilder {
  readonly root = new THREE.Group();
  readonly collision = new CollisionWorld();
  readonly solids: THREE.Object3D[] = [];
  readonly doors: Door[] = [];
  readonly triggers: Trigger[] = [];
  readonly areas: Area[] = [];
  private readonly animations: Array<(dt: number, t: number) => void> = [];
  /** id → standing pose, see Level.locate. */
  readonly locations = new Map<string, Spawn>();
  private time = 0;

  constructor(readonly height = 4) {}

  /** Solid box: visual + collision + ray occluder. */
  solid(cx: number, cy: number, cz: number, sx: number, sy: number, sz: number, mat: THREE.Material = materials.wall): THREE.Mesh {
    const m = this.box(cx, cy, cz, sx, sy, sz, mat);
    this.collision.addBox(cx, cz, sx, sz);
    return m;
  }

  /** Visual box that still blocks the interaction ray, but not the player. */
  box(cx: number, cy: number, cz: number, sx: number, sy: number, sz: number, mat: THREE.Material): THREE.Mesh {
    const g = new THREE.BoxGeometry(sx, sy, sz);
    if (mat === materials.wall) scaleBoxUVs(g, sx, sy, sz);
    const m = new THREE.Mesh(g, mat);
    m.position.set(cx, cy, cz);
    this.root.add(m);
    this.solids.push(m);
    return m;
  }

  /** Wall running along X at depth z, from x1 to x2, with doorways (centre = x). */
  wallAlongX(z: number, x1: number, x2: number, doorways: DoorwaySpec[] = []): void {
    this.wall('x', z, x1, x2, doorways);
  }

  /** Wall running along Z at x, from z1 to z2 (z1 < z2), with doorways (centre = z). */
  wallAlongZ(x: number, z1: number, z2: number, doorways: DoorwaySpec[] = []): void {
    this.wall('z', x, z1, z2, doorways);
  }

  /**
   * Generic wall along an axis. `u` runs along the wall, `line` is the fixed
   * coordinate across it. Doorways get a lintel, a glowing frame and
   * (optionally) a sliding door.
   */
  private wall(axis: 'x' | 'z', line: number, from: number, to: number, doorways: DoorwaySpec[]): void {
    const H = this.height;
    // Box helper in (u, line) space → world.
    const put = (solid: boolean, u: number, y: number, su: number, sy: number, sl: number, mat: THREE.Material) =>
      axis === 'x'
        ? (solid ? this.solid(u, y, line, su, sy, sl, mat) : this.box(u, y, line, su, sy, sl, mat))
        : solid ? this.solid(line, y, u, sl, sy, su, mat) : this.box(line, y, u, sl, sy, su, mat);

    let start = from;
    for (const d of [...doorways].sort((a, b) => a.x - b.x)) {
      const w = d.width ?? DOOR_W;
      const a = d.x - w / 2;
      const b = d.x + w / 2;
      if (a > start) put(true, (start + a) / 2, H / 2, a - start, H, T, materials.wall);
      put(false, d.x, (H + DOOR_H) / 2, w, H - DOOR_H, T, materials.wall); // lintel
      // Glowing frame, slightly proud of the wall on both sides
      const frame = d.frame ?? materials.accentCyan;
      put(false, d.x, DOOR_H + 0.04, w + 0.16, 0.08, T + 0.06, frame);
      put(false, a - 0.04, DOOR_H / 2, 0.08, DOOR_H, T + 0.06, frame);
      put(false, b + 0.04, DOOR_H / 2, 0.08, DOOR_H, T + 0.06, frame);
      if (d.door !== false) {
        const blocker = this.collision.add(
          axis === 'x'
            ? { minX: a, maxX: b, minZ: line - 0.06, maxZ: line + 0.06 }
            : { minX: line - 0.06, maxX: line + 0.06, minZ: a, maxZ: b },
        );
        const door = axis === 'x' ? new Door(d.x, line, w, DOOR_H, blocker) : new Door(line, d.x, w, DOOR_H, blocker, true);
        this.root.add(door.root);
        this.solids.push(...door.solids);
        this.doors.push(door);
      }
      start = b;
    }
    if (to > start) put(true, (start + to) / 2, H / 2, to - start, H, T, materials.wall);
  }

  /** Floor, ceiling, light panels (with a few real lights) and cove strips. */
  room(a: Area, panels: Array<[number, number]>, lights: Array<[number, number]> = panels, opts: { cove?: boolean } = {}): void {
    this.areas.push(a);
    const H = this.height;
    const w = a.maxX - a.minX;
    const d = a.maxZ - a.minZ;
    const cx = (a.minX + a.maxX) / 2;
    const cz = (a.minZ + a.maxZ) / 2;

    const fg = new THREE.PlaneGeometry(w, d);
    scalePlaneUVs(fg, w, d);
    const floor = new THREE.Mesh(fg, materials.floor);
    floor.rotation.x = -Math.PI / 2;
    floor.position.set(cx, 0, cz);
    this.root.add(floor);

    const cg = new THREE.PlaneGeometry(w, d);
    scalePlaneUVs(cg, w, d);
    const ceil = new THREE.Mesh(cg, materials.ceiling);
    ceil.rotation.x = Math.PI / 2;
    ceil.position.set(cx, H, cz);
    this.root.add(ceil);

    for (const [lx, lz] of panels) {
      const panel = new THREE.Mesh(new THREE.BoxGeometry(1.8, 0.06, 0.45), materials.lightPanel);
      panel.position.set(lx, H - 0.03, lz);
      this.root.add(panel);
    }
    for (const [lx, lz] of lights) {
      const light = new THREE.PointLight(0xd5e4ff, 17, 14, 1.5);
      light.position.set(lx, H - 0.5, lz);
      this.root.add(light);
    }

    if (opts.cove !== false) {
      // Cove light strips where walls meet the ceiling
      const y = H - 0.18;
      const inset = T / 2 + 0.03;
      this.decor(cx, y, a.minZ + inset, w - 2 * inset, 0.05, 0.05, materials.coveStrip);
      this.decor(cx, y, a.maxZ - inset, w - 2 * inset, 0.05, 0.05, materials.coveStrip);
      this.decor(a.minX + inset, y, cz, 0.05, 0.05, d - 2 * inset, materials.coveStrip);
      this.decor(a.maxX - inset, y, cz, 0.05, 0.05, d - 2 * inset, materials.coveStrip);
    }
  }

  /** Purely decorative mesh (no collision, does not block the ray). */
  decor(cx: number, cy: number, cz: number, sx: number, sy: number, sz: number, mat: THREE.Material): THREE.Mesh {
    const m = new THREE.Mesh(new THREE.BoxGeometry(sx, sy, sz), mat);
    m.position.set(cx, cy, cz);
    this.root.add(m);
    return m;
  }

  trigger(rect: Rect, onEnter: () => void): void {
    this.triggers.push({ rect, onEnter });
  }

  animate(fn: (dt: number, t: number) => void): void {
    this.animations.push(fn);
  }

  /** Finishes construction and returns a Level. */
  build(title: string, spawn: Spawn): Level {
    const { root, collision, solids, doors, triggers, areas, animations } = this;
    const inside = new Set<Trigger>();
    root.add(new THREE.HemisphereLight(0x9cbcff, 0x1a1612, 0.45));
    return {
      title,
      root,
      collision,
      solids,
      spawn,
      locate: (id) => this.locations.get(id),
      areaAt: (x, z) => areas.find((a) => x >= a.minX && x <= a.maxX && z >= a.minZ && z <= a.maxZ)?.name,
      update: (dt, px, pz, ahead) => {
        this.time += dt;
        for (const d of doors) d.update(dt, px, pz, ahead);
        for (const fn of animations) fn(dt, this.time);
        for (const tr of triggers) {
          const r = tr.rect;
          const isIn = px >= r.minX && px <= r.maxX && pz >= r.minZ && pz <= r.maxZ;
          if (isIn && !inside.has(tr)) {
            inside.add(tr);
            tr.onEnter();
          } else if (!isIn) inside.delete(tr);
        }
      },
      dispose: () => disposeObject(root),
    };
  }
}

/** Frees GPU resources of a level; shared materials (and their textures) are kept. */
export function disposeObject(root: THREE.Object3D): void {
  root.traverse((o) => {
    const mesh = o as THREE.Mesh;
    if (mesh.geometry) mesh.geometry.dispose();
    const mats = mesh.material ? (Array.isArray(mesh.material) ? mesh.material : [mesh.material]) : [];
    for (const m of mats) {
      if (sharedMaterials.has(m)) continue;
      for (const v of Object.values(m)) if (v instanceof THREE.Texture) v.dispose();
      m.dispose();
    }
  });
  root.removeFromParent();
}
