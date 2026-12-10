import * as THREE from 'three';

const PX_PER_M = 320;
export const MONO = 'ui-monospace, "JetBrains Mono", Menlo, Consolas, monospace';

/**
 * Flat in-world display (canvas texture on a plane). Faces +Z.
 * Use for short, glanceable text only; anything to read in detail is HTML.
 */
export function createSign(
  width: number,
  height: number,
  draw: (ctx: CanvasRenderingContext2D, w: number, h: number) => void,
  opts: { transparent?: boolean; opacity?: number; side?: THREE.Side } = {},
): THREE.Mesh<THREE.PlaneGeometry, THREE.MeshBasicMaterial> {
  const c = document.createElement('canvas');
  c.width = Math.round(width * PX_PER_M);
  c.height = Math.round(height * PX_PER_M);
  const ctx = c.getContext('2d')!;
  draw(ctx, c.width, c.height);
  const tex = new THREE.CanvasTexture(c);
  tex.colorSpace = THREE.SRGBColorSpace;
  tex.anisotropy = 8;
  const mat = new THREE.MeshBasicMaterial({
    map: tex,
    transparent: opts.transparent ?? false,
    opacity: opts.opacity ?? 1,
    toneMapped: false,
    depthWrite: !opts.transparent,
    side: opts.side ?? THREE.DoubleSide,
  });
  return new THREE.Mesh(new THREE.PlaneGeometry(width, height), mat);
}

/** Redraws a sign made by createSign (e.g. when a triage state changes). */
export function redrawSign(
  sign: THREE.Mesh<THREE.PlaneGeometry, THREE.MeshBasicMaterial>,
  draw: (ctx: CanvasRenderingContext2D, w: number, h: number) => void,
): void {
  const tex = sign.material.map!;
  const c = tex.image as HTMLCanvasElement;
  const ctx = c.getContext('2d')!;
  ctx.clearRect(0, 0, c.width, c.height);
  ctx.textAlign = 'left';
  draw(ctx, c.width, c.height);
  tex.needsUpdate = true;
}

/** Shortens text with an ellipsis to fit maxWidth (current ctx font). */
export function fit(ctx: CanvasRenderingContext2D, text: string, maxWidth: number): string {
  if (ctx.measureText(text).width <= maxWidth) return text;
  let t = text;
  while (t.length > 1 && ctx.measureText(t + '…').width > maxWidth) t = t.slice(0, -1);
  return t + '…';
}

/** Rounded rectangle path helper. */
export function roundRect(ctx: CanvasRenderingContext2D, x: number, y: number, w: number, h: number, r: number): void {
  ctx.beginPath();
  ctx.roundRect(x, y, w, h, r);
}
