import type { Point } from '../levels/runLayout';

/** Seconds for a fly-over; long trips get faster, never slower than this range. */
const MIN_S = 0.45;
const MAX_S = 1.5;
const SPEED = 16; // m/s at which the duration starts to be capped
const LOOK_AHEAD = 2.2; // m: where the camera looks while moving

/**
 * Fast camera fly-over along a path (N, map click, H). Pure maths: the caller
 * places the camera from `pose` every frame. Eased in and out; looks along the
 * path and turns to `endYaw` while arriving.
 */
export class Travel {
  private readonly cum: number[] = [0];
  readonly length: number;
  readonly duration: number;
  private t = 0;
  private yaw: number;

  constructor(
    private readonly path: Point[],
    startYaw: number,
    private readonly endYaw: number,
  ) {
    for (let i = 1; i < path.length; i++) {
      this.cum.push(this.cum[i - 1] + Math.hypot(path[i].x - path[i - 1].x, path[i].z - path[i - 1].z));
    }
    this.length = this.cum[this.cum.length - 1];
    this.duration = Math.min(MAX_S, Math.max(MIN_S, this.length / SPEED));
    this.yaw = startYaw;
  }

  get done(): boolean {
    return this.t >= this.duration;
  }

  /** Progress 0..1 (eased), e.g. for an FOV kick. */
  get progress(): number {
    return ease(Math.min(1, this.t / this.duration));
  }

  /** Skip to the end. */
  finish(): void {
    this.t = this.duration;
  }

  /** Point a bit further along the path: doors there start opening in time. */
  get ahead(): Point {
    return this.at(this.progress * this.length + 4);
  }

  /** Advances and returns the camera pose. */
  update(dt: number): { x: number; z: number; yaw: number } {
    this.t = Math.min(this.duration, this.t + dt);
    const k = this.progress;
    const s = k * this.length;
    const p = this.at(s);
    // Look along the path, blend into the final view direction on arrival
    const a = this.at(s + LOOK_AHEAD);
    const along = Math.hypot(a.x - p.x, a.z - p.z) > 0.05 ? Math.atan2(-(a.x - p.x), -(a.z - p.z)) : this.endYaw;
    const arrive = Math.max(0, (k - 0.7) / 0.3);
    const target = lerpAngle(along, this.endYaw, arrive * arrive);
    // Damped turning, but exact at the end
    this.yaw = this.done ? this.endYaw : lerpAngle(this.yaw, target, 1 - Math.exp(-14 * dt));
    return { x: p.x, z: p.z, yaw: this.yaw };
  }

  private at(s: number): Point {
    const d = Math.max(0, Math.min(this.length, s));
    let i = 1;
    while (i < this.cum.length - 1 && this.cum[i] < d) i++;
    const a = this.path[i - 1];
    const b = this.path[i] ?? a;
    const seg = this.cum[i] - this.cum[i - 1];
    const f = seg > 0 ? (d - this.cum[i - 1]) / seg : 1;
    return { x: a.x + (b.x - a.x) * f, z: a.z + (b.z - a.z) * f };
  }
}

const ease = (t: number) => (t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2);

function lerpAngle(a: number, b: number, t: number): number {
  let d = (b - a) % (Math.PI * 2);
  if (d > Math.PI) d -= Math.PI * 2;
  if (d < -Math.PI) d += Math.PI * 2;
  return a + d * t;
}
