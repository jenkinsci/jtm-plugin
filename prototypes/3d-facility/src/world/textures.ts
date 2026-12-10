import * as THREE from 'three';

/**
 * Procedural surface textures drawn on canvases: no asset downloads, tiny
 * bundle, easy to tweak. Each texture covers TILE metres; geometry UVs are
 * scaled to world size (see scaleBoxUVs / scalePlaneUVs) so one shared
 * material tiles correctly on surfaces of any size.
 */

export const TILE = 2; // metres covered by one texture repeat

interface SurfaceMaps {
  map: THREE.CanvasTexture;
  bump: THREE.CanvasTexture;
}

const SIZE = 512;

function canvas(): [HTMLCanvasElement, CanvasRenderingContext2D] {
  const c = document.createElement('canvas');
  c.width = c.height = SIZE;
  return [c, c.getContext('2d')!];
}

function toTexture(c: HTMLCanvasElement, color: boolean): THREE.CanvasTexture {
  const t = new THREE.CanvasTexture(c);
  t.wrapS = t.wrapT = THREE.RepeatWrapping;
  t.anisotropy = 8;
  if (color) t.colorSpace = THREE.SRGBColorSpace;
  return t;
}

function noise(ctx: CanvasRenderingContext2D, amount: number, seed: number): void {
  const img = ctx.getImageData(0, 0, SIZE, SIZE);
  let s = seed;
  for (let i = 0; i < img.data.length; i += 4) {
    s = (Math.imul(s, 1664525) + 1013904223) >>> 0;
    const n = ((s / 2 ** 32) - 0.5) * amount;
    img.data[i] += n;
    img.data[i + 1] += n;
    img.data[i + 2] += n;
  }
  ctx.putImageData(img, 0, 0);
}

/** Draws the same layout twice: once as colour, once as height (white = raised). */
function surface(draw: (ctx: CanvasRenderingContext2D, height: boolean) => void, noiseAmount: number, seed: number): SurfaceMaps {
  const [cm, cmx] = canvas();
  draw(cmx, false);
  noise(cmx, noiseAmount, seed);
  const [cb, cbx] = canvas();
  draw(cbx, true);
  return { map: toTexture(cm, true), bump: toTexture(cb, false) };
}

/** 2×2 m of floor: four 1 m plates, bevelled seams, bolt heads, one grille plate. */
export const floorMaps = (): SurfaceMaps =>
  surface((ctx, h) => {
    const half = SIZE / 2;
    ctx.fillStyle = h ? '#808080' : '#5d646d';
    ctx.fillRect(0, 0, SIZE, SIZE);
    for (const [x, y] of [[0, 0], [half, 0], [0, half], [half, half]]) {
      ctx.fillStyle = h ? '#9a9a9a' : x === y ? '#666e78' : '#5f6670';
      ctx.fillRect(x + 4, y + 4, half - 8, half - 8);
      ctx.fillStyle = h ? '#c0c0c0' : '#7b838d';
      for (const [bx, by] of [[14, 14], [half - 14, 14], [14, half - 14], [half - 14, half - 14]]) {
        ctx.beginPath();
        ctx.arc(x + bx, y + by, 4, 0, Math.PI * 2);
        ctx.fill();
      }
    }
    // Grille on one plate
    ctx.fillStyle = h ? '#404040' : '#3a4048';
    for (let i = 0; i < 10; i++) ctx.fillRect(half + 40, half + 40 + i * 17, half - 80, 8);
    // Seams
    ctx.fillStyle = h ? '#202020' : '#2b3036';
    ctx.fillRect(0, 0, SIZE, 4);
    ctx.fillRect(0, 0, 4, SIZE);
    ctx.fillRect(0, half - 2, SIZE, 4);
    ctx.fillRect(half - 2, 0, 4, SIZE);
  }, 10, 7);

/** 2×2 m of wall: two tall panels with an inset, seams and a horizontal rail. */
export const wallMaps = (): SurfaceMaps =>
  surface((ctx, h) => {
    const half = SIZE / 2;
    ctx.fillStyle = h ? '#808080' : '#7a838e';
    ctx.fillRect(0, 0, SIZE, SIZE);
    for (const x of [0, half]) {
      ctx.fillStyle = h ? '#6a6a6a' : '#727b86';
      ctx.fillRect(x + 26, 26, half - 52, SIZE - 52);
      ctx.fillStyle = h ? '#5a5a5a' : '#6b737e';
      ctx.fillRect(x + 40, 40, half - 80, SIZE - 80);
    }
    // Horizontal rail
    ctx.fillStyle = h ? '#b0b0b0' : '#8a939e';
    ctx.fillRect(0, SIZE * 0.62, SIZE, 14);
    // Seams
    ctx.fillStyle = h ? '#202020' : '#3d434b';
    ctx.fillRect(0, 0, SIZE, 3);
    ctx.fillRect(0, 0, 3, SIZE);
    ctx.fillRect(half - 1, 0, 3, SIZE);
  }, 8, 11);

/** 2×2 m of ceiling: coarse grid. */
export const ceilingMaps = (): SurfaceMaps =>
  surface((ctx, h) => {
    ctx.fillStyle = h ? '#808080' : '#3b4048';
    ctx.fillRect(0, 0, SIZE, SIZE);
    ctx.fillStyle = h ? '#c0c0c0' : '#4a5059';
    for (let i = 0; i < 4; i++) {
      ctx.fillRect(i * (SIZE / 4), 0, 6, SIZE);
      ctx.fillRect(0, i * (SIZE / 4), SIZE, 6);
    }
  }, 6, 3);

/**
 * Scales a BoxGeometry's UVs so 1 UV unit = TILE metres on every face.
 * Face order in three.js BoxGeometry: +x, -x, +y, -y, +z, -z (4 vertices each).
 */
export function scaleBoxUVs(g: THREE.BoxGeometry, sx: number, sy: number, sz: number): void {
  const uv = g.attributes.uv as THREE.BufferAttribute;
  const dims: Array<[number, number]> = [
    [sz, sy], [sz, sy],
    [sx, sz], [sx, sz],
    [sx, sy], [sx, sy],
  ];
  for (let face = 0; face < 6; face++) {
    const [u, v] = dims[face];
    for (let i = 0; i < 4; i++) {
      const idx = face * 4 + i;
      uv.setXY(idx, (uv.getX(idx) * u) / TILE, (uv.getY(idx) * v) / TILE);
    }
  }
  uv.needsUpdate = true;
}

export function scalePlaneUVs(g: THREE.PlaneGeometry, w: number, h: number): void {
  const uv = g.attributes.uv as THREE.BufferAttribute;
  for (let i = 0; i < uv.count; i++) uv.setXY(i, (uv.getX(i) * w) / TILE, (uv.getY(i) * h) / TILE);
  uv.needsUpdate = true;
}
