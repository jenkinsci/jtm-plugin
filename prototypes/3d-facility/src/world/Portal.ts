import * as THREE from 'three';
import type { LevelBuilder } from './Level';
import { DOOR_H, T } from './Level';
import { materials } from './materials';
import { createSign } from './Sign';

export interface PortalSpec {
  /** Centre x of the opening in a wall along X. */
  x: number;
  /** Wall line z. */
  z: number;
  /** +1: the portal faces +Z (player comes from +Z); -1: faces -Z. */
  facing: 1 | -1;
  color: number;
  width?: number;
  /** Sign above the portal. */
  sign: { width: number; height: number; draw: (ctx: CanvasRenderingContext2D, w: number, h: number) => void };
  onEnter(): void;
}

const DEPTH = 0.7;

/**
 * A recessed gate with an animated energy field. Walking into it (or the
 * caller's E interaction) fires onEnter. The wall itself must be built by the
 * caller with a matching doorway ({ x, door: false, width }).
 */
export function addPortal(b: LevelBuilder, p: PortalSpec): THREE.Object3D {
  const w = p.width ?? 2.2;
  const back = p.z - p.facing * DEPTH;

  // Recess: back wall + side walls behind the wall line
  b.solid(p.x, DOOR_H / 2, back - p.facing * 0.1, w + 0.4, DOOR_H, 0.2, materials.wall);
  b.solid(p.x - w / 2 - 0.1, DOOR_H / 2, (p.z + back) / 2, 0.2, DOOR_H, DEPTH, materials.wall);
  b.solid(p.x + w / 2 + 0.1, DOOR_H / 2, (p.z + back) / 2, 0.2, DOOR_H, DEPTH, materials.wall);
  b.box(p.x, DOOR_H + 0.1, (p.z + back) / 2, w + 0.4, 0.2, DEPTH, materials.wall);

  // Energy field
  const tex = fieldTexture(p.color);
  const field = new THREE.Mesh(
    new THREE.PlaneGeometry(w - 0.06, DOOR_H - 0.06),
    new THREE.MeshBasicMaterial({
      map: tex, transparent: true, opacity: 0.85, blending: THREE.AdditiveBlending,
      depthWrite: false, side: THREE.DoubleSide, toneMapped: false,
    }),
  );
  field.position.set(p.x, DOOR_H / 2, back + p.facing * 0.12);
  if (p.facing < 0) field.rotation.y = Math.PI;
  b.root.add(field);
  b.solids.push(field);

  const light = new THREE.PointLight(p.color, 6, 6, 2);
  light.position.set(p.x, 1.6, p.z + p.facing * 0.6);
  b.root.add(light);

  // Sign above the opening, on the room side of the wall
  const sign = createSign(p.sign.width, p.sign.height, p.sign.draw);
  sign.position.set(p.x, DOOR_H + 0.2 + p.sign.height / 2, p.z + p.facing * (T / 2 + 0.02));
  if (p.facing < 0) sign.rotation.y = Math.PI;
  b.root.add(sign);

  b.animate((_dt, t) => {
    tex.offset.y = -t * 0.35;
    light.intensity = 5 + Math.sin(t * 2.1) * 1.2;
  });

  // Trigger: the recess plus a little in front of the wall line
  const zA = back;
  const zB = p.z + p.facing * 0.05;
  b.trigger({ minX: p.x - w / 2, maxX: p.x + w / 2, minZ: Math.min(zA, zB), maxZ: Math.max(zA, zB) }, p.onEnter);
  return field;
}

function fieldTexture(color: number): THREE.CanvasTexture {
  const c = document.createElement('canvas');
  c.width = 64;
  c.height = 256;
  const ctx = c.getContext('2d')!;
  const col = new THREE.Color(color);
  const rgb = `${Math.round(col.r * 255)},${Math.round(col.g * 255)},${Math.round(col.b * 255)}`;
  const g = ctx.createLinearGradient(0, 0, 0, 256);
  for (let i = 0; i <= 8; i++) g.addColorStop(i / 8, `rgba(${rgb},${i % 2 ? 0.55 : 0.18})`);
  ctx.fillStyle = g;
  ctx.fillRect(0, 0, 64, 256);
  ctx.fillStyle = `rgba(${rgb},0.9)`;
  for (let y = 0; y < 256; y += 32) ctx.fillRect(0, y, 64, 2);
  const tex = new THREE.CanvasTexture(c);
  tex.wrapS = tex.wrapT = THREE.RepeatWrapping;
  tex.repeat.set(1, 2);
  tex.colorSpace = THREE.SRGBColorSpace;
  return tex;
}
