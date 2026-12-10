import * as THREE from 'three';
import type { Rect } from './CollisionWorld';
import { materials } from './materials';

const OPEN_DISTANCE = 3.2; // metres from the door centre
const SPEED = 3.2; // openness per second (0..1)

/**
 * Sliding double door in a wall that runs along X. Opens automatically when
 * the player approaches (no key press: doors must never slow the workflow),
 * blocks while mostly closed.
 */
export class Door {
  readonly root = new THREE.Group();
  private readonly left: THREE.Mesh;
  private readonly right: THREE.Mesh;
  private readonly lamp: THREE.MeshStandardMaterial;
  private openness = 0;
  private readonly halfW: number;

  constructor(
    private readonly x: number,
    private readonly z: number,
    width: number,
    height: number,
    private readonly blocker: Rect,
    /** Door in a wall that runs along Z (panels slide along Z). */
    alongZ = false,
  ) {
    this.halfW = width / 2;
    const panelGeo = new THREE.BoxGeometry(this.halfW, height, 0.1);
    this.left = new THREE.Mesh(panelGeo, materials.doorPanel);
    this.right = new THREE.Mesh(panelGeo, materials.doorPanel);
    this.lamp = new THREE.MeshStandardMaterial({ color: 0x000000, emissive: 0x2ad4ff, emissiveIntensity: 2 });
    // Glowing vertical seam stripe on each panel
    const stripeGeo = new THREE.BoxGeometry(0.05, height * 0.7, 0.12);
    for (const [panel, side] of [[this.left, 1], [this.right, -1]] as const) {
      panel.position.y = height / 2;
      const stripe = new THREE.Mesh(stripeGeo, this.lamp);
      stripe.position.x = side * (this.halfW / 2 - 0.12);
      panel.add(stripe);
      this.root.add(panel);
    }
    this.root.position.set(x, 0, z);
    if (alongZ) this.root.rotation.y = Math.PI / 2;
    this.apply();
  }

  /** Meshes that should block the interaction ray. */
  get solids(): THREE.Object3D[] {
    return [this.left, this.right];
  }

  /** `ahead`: a second point that opens the door too (camera fly-over looks ahead). */
  update(dt: number, px: number, pz: number, ahead?: { x: number; z: number }): void {
    const near =
      Math.hypot(px - this.x, pz - this.z) < OPEN_DISTANCE ||
      (!!ahead && Math.hypot(ahead.x - this.x, ahead.z - this.z) < OPEN_DISTANCE);
    const target = near ? 1 : 0;
    if (this.openness === target) return;
    const step = SPEED * dt;
    this.openness = target > this.openness ? Math.min(1, this.openness + step) : Math.max(0, this.openness - step);
    this.apply();
  }

  private apply(): void {
    // Ease in/out for a mechanical feel
    const t = this.openness * this.openness * (3 - 2 * this.openness);
    const slide = t * (this.halfW - 0.08);
    this.left.position.x = -this.halfW / 2 - slide;
    this.right.position.x = this.halfW / 2 + slide;
    this.blocker.enabled = this.openness < 0.75;
    this.lamp.emissive.setHex(this.openness > 0.5 ? 0x2ee59d : 0x2ad4ff);
  }
}
