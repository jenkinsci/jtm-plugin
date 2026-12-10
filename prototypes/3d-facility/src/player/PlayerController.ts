import * as THREE from 'three';
import type { Input } from '../core/Input';
import type { CollisionWorld } from '../world/CollisionWorld';

export interface PlayerOptions {
  eyeHeight: number;
  radius: number;
  walkSpeed: number;
  sprintSpeed: number;
  /** Radians per pixel of mouse movement. */
  lookSensitivity: number;
  /** Radians per second when turning with the arrow keys. */
  keyTurnSpeed: number;
}

const DEFAULTS: PlayerOptions = {
  eyeHeight: 1.65,
  radius: 0.35,
  walkSpeed: 4.0,
  sprintSpeed: 7.5,
  lookSensitivity: 0.0022,
  keyTurnSpeed: 2.4,
};

/** Acceleration-based first-person walker with collision on the floor plane. */
export class PlayerController {
  readonly opts: PlayerOptions;
  enabled = false;
  private yaw = 0;
  private pitch = 0;
  private readonly velocity = new THREE.Vector2(); // x/z in world space
  private readonly position = new THREE.Vector2();
  private bobPhase = 0;

  constructor(
    private readonly camera: THREE.PerspectiveCamera,
    private readonly input: Input,
    private collision: CollisionWorld,
    opts: Partial<PlayerOptions> = {},
  ) {
    this.opts = { ...DEFAULTS, ...opts };
  }

  /** Switches to another level's collision. */
  setCollision(c: CollisionWorld): void {
    this.collision = c;
  }

  /** Places the player; yaw 0 looks towards -Z. */
  teleport(x: number, z: number, yaw = this.yaw): void {
    this.position.set(x, z);
    this.velocity.set(0, 0);
    this.yaw = yaw;
    this.pitch = 0;
    this.applyCamera(0);
  }

  get x(): number {
    return this.position.x;
  }

  get z(): number {
    return this.position.y;
  }

  /** Current yaw (0 looks towards -Z). */
  get heading(): number {
    return this.yaw;
  }

  update(dt: number): void {
    const { dx, dy } = this.input.consumeMouse();
    if (!this.enabled) {
      this.velocity.set(0, 0);
      return;
    }

    // --- look ---
    // Arrow keys turn as an alternative to the mouse – needed on laptops whose
    // OS disables the touchpad while a key is held ("disable while typing").
    let turn = 0;
    if (this.input.isDown('ArrowLeft')) turn += 1;
    if (this.input.isDown('ArrowRight')) turn -= 1;
    this.yaw += turn * this.opts.keyTurnSpeed * dt;
    this.yaw -= dx * this.opts.lookSensitivity;
    this.pitch -= dy * this.opts.lookSensitivity;
    const limit = Math.PI / 2 - 0.05;
    this.pitch = Math.max(-limit, Math.min(limit, this.pitch));

    // --- wish direction (camera relative, flattened) ---
    let fwd = 0;
    let strafe = 0;
    if (this.input.isDown('KeyW') || this.input.isDown('ArrowUp')) fwd += 1;
    if (this.input.isDown('KeyS') || this.input.isDown('ArrowDown')) fwd -= 1;
    if (this.input.isDown('KeyD')) strafe += 1;
    if (this.input.isDown('KeyA')) strafe -= 1;

    const sin = Math.sin(this.yaw);
    const cos = Math.cos(this.yaw);
    // forward = (-sin, -cos), right = (cos, -sin)
    let wx = -sin * fwd + cos * strafe;
    let wz = -cos * fwd - sin * strafe;
    const len = Math.hypot(wx, wz);
    if (len > 0) {
      wx /= len;
      wz /= len;
    }

    const sprint = this.input.isDown('ShiftLeft') || this.input.isDown('ShiftRight');
    const speed = sprint ? this.opts.sprintSpeed : this.opts.walkSpeed;

    // Exponential approach to the target velocity: snappy but not jerky.
    const accel = len > 0 ? 14 : 10;
    const k = 1 - Math.exp(-accel * dt);
    this.velocity.x += (wx * speed - this.velocity.x) * k;
    this.velocity.y += (wz * speed - this.velocity.y) * k;
    if (this.velocity.lengthSq() < 1e-4) this.velocity.set(0, 0);

    // --- move with collision ---
    const next = this.collision.move(
      { x: this.position.x, z: this.position.y },
      { x: this.velocity.x * dt, z: this.velocity.y * dt },
      this.opts.radius,
    );
    // Kill velocity that went into a wall so we don't "stick" when turning away.
    if (dt > 0) {
      this.velocity.set((next.x - this.position.x) / dt, (next.z - this.position.y) / dt);
    }
    this.position.set(next.x, next.z);

    this.applyCamera(dt);
  }

  private applyCamera(dt: number): void {
    // Subtle head bob proportional to ground speed.
    const groundSpeed = this.velocity.length();
    this.bobPhase += dt * groundSpeed * 2.2;
    const bobAmount = Math.min(groundSpeed / this.opts.sprintSpeed, 1) * 0.035;
    const bob = Math.sin(this.bobPhase) * bobAmount;

    this.camera.position.set(this.position.x, this.opts.eyeHeight + bob, this.position.y);
    this.camera.rotation.set(this.pitch, this.yaw, 0);
  }
}
