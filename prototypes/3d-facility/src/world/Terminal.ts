import * as THREE from 'three';
import type { TriageState } from '../data/model';
import { hex, materials, triageColors } from './materials';
import { createSign, fit, MONO, redrawSign } from './Sign';

export interface StationSpec {
  /** Big status word, e.g. "FAILED". */
  headline: string;
  /** Primary line (short test name). */
  title: string;
  /** Up to three smaller lines on the console screen. */
  lines: string[];
  /** Status colour. */
  color: number;
  /** Pulse the lights (used for failures). */
  alert?: boolean;
  /** Draw the floating sign above the station (default true). */
  holo?: boolean;
}

/** Footprint on the floor plane (for collision), local units. */
export const TERMINAL_FOOTPRINT = { sizeX: 1.4, sizeZ: 0.8 };

export interface Station {
  root: THREE.Group;
  setHighlighted(on: boolean): void;
  /** Investigation progress: stops the alert pulse, recolours ring + tag. Status stays. */
  setTriage(state: TriageState): void;
  update(dt: number, t: number): void;
}

/**
 * Diagnostic console: desk with status strip, angled screen, floor ring and a
 * floating holographic sign readable from across the room. No light source of
 * its own (dozens of point lights would cost too much); the glow comes from
 * emissive materials + bloom.
 * Purely visual; interaction is attached by the caller. Local front faces +Z.
 */
export function createStation(spec: StationSpec): Station {
  const root = new THREE.Group();
  root.name = 'station';

  // Desk: body + top plate + kick plate
  const desk = new THREE.Mesh(new THREE.BoxGeometry(1.4, 0.9, 0.8), materials.prop);
  desk.position.y = 0.45;
  root.add(desk);
  const top = new THREE.Mesh(new THREE.BoxGeometry(1.5, 0.06, 0.9), materials.trim);
  top.position.y = 0.93;
  root.add(top);

  const accent = new THREE.MeshStandardMaterial({ color: 0x000000, emissive: spec.color, emissiveIntensity: 2.2 });
  const strip = new THREE.Mesh(new THREE.BoxGeometry(1.44, 0.04, 0.02), accent);
  strip.position.set(0, 0.84, 0.41);
  root.add(strip);
  const kick = new THREE.Mesh(new THREE.BoxGeometry(1.42, 0.03, 0.02), accent);
  kick.position.set(0, 0.1, 0.41);
  root.add(kick);

  // Screen
  const stand = new THREE.Mesh(new THREE.BoxGeometry(0.12, 0.35, 0.12), materials.trim);
  stand.position.set(0, 1.12, -0.2);
  root.add(stand);
  const pivot = new THREE.Group();
  pivot.position.set(0, 1.55, -0.18);
  pivot.rotation.x = -0.18;
  root.add(pivot);
  pivot.add(new THREE.Mesh(new THREE.BoxGeometry(1.24, 0.76, 0.06), materials.trim));
  const screen = createSign(1.16, 0.68, (ctx, w, h) => drawScreen(ctx, w, h, spec));
  screen.position.z = 0.031;
  pivot.add(screen);
  // Triage tag on top of the screen frame (hidden while not investigated)
  const tag = createSign(0.9, 0.17, () => {});
  tag.position.set(0, 0.48, 0.0);
  tag.visible = false;
  pivot.add(tag);

  // Floor ring in status colour
  const ringMat = new THREE.MeshBasicMaterial({ color: spec.color, transparent: true, opacity: 0.55, toneMapped: false });
  const ring = new THREE.Mesh(new THREE.RingGeometry(0.95, 1.05, 48), ringMat);
  ring.rotation.x = -Math.PI / 2;
  ring.position.set(0, 0.01, 0.15);
  root.add(ring);

  // Holographic sign
  let holo: ReturnType<typeof createSign> | undefined;
  if (spec.holo !== false) {
    holo = createSign(2.3, 0.95, (ctx, w, h) => drawHolo(ctx, w, h, spec), { transparent: true, opacity: 0.92 });
    holo.position.set(0, 2.85, 0);
    root.add(holo);
  }

  let highlighted = false;
  let done = false;
  return {
    root,
    setHighlighted(on) {
      highlighted = on;
    },
    setTriage(state) {
      done = state !== 'NOT_INVESTIGATED';
      ringMat.color.setHex(done ? triageColors[state] : spec.color);
      tag.visible = done;
      if (done) redrawSign(tag, (ctx, w, h) => drawTag(ctx, w, h, state));
      if (holo) holo.material.opacity = done ? 0.4 : 0.92;
    },
    update(_dt, t) {
      const pulse = spec.alert && !done ? 0.5 + 0.5 * Math.sin(t * 3.2) : 1;
      accent.emissiveIntensity = highlighted ? 5 : 1.6 + pulse * 1.6;
      ringMat.opacity = highlighted ? 0.95 : 0.35 + pulse * 0.25;
      if (holo) holo.position.y = 2.85 + Math.sin(t * 1.3) * 0.03;
    },
  };
}

function drawScreen(ctx: CanvasRenderingContext2D, w: number, h: number, spec: StationSpec): void {
  const c = hex(spec.color);
  ctx.fillStyle = '#04080c';
  ctx.fillRect(0, 0, w, h);
  ctx.fillStyle = 'rgba(255,255,255,0.025)';
  for (let y = 0; y < h; y += 4) ctx.fillRect(0, y, w, 1);
  ctx.strokeStyle = c;
  ctx.lineWidth = 6;
  ctx.strokeRect(14, 14, w - 28, h - 28);
  ctx.textBaseline = 'top';
  ctx.fillStyle = c;
  ctx.font = `bold ${Math.round(h * 0.2)}px ${MONO}`;
  ctx.fillText(spec.headline, 40, 36);
  ctx.fillStyle = '#e4edf6';
  ctx.font = `bold ${Math.round(h * 0.085)}px ${MONO}`;
  ctx.fillText(fit(ctx, spec.title, w - 80), 40, h * 0.36);
  ctx.fillStyle = '#9fb0c2';
  ctx.font = `${Math.round(h * 0.07)}px ${MONO}`;
  spec.lines.slice(0, 3).forEach((line, i) => ctx.fillText(fit(ctx, line, w - 80), 40, h * 0.52 + i * h * 0.11));
}

function drawHolo(ctx: CanvasRenderingContext2D, w: number, h: number, spec: StationSpec): void {
  const c = hex(spec.color);
  const grad = ctx.createLinearGradient(0, 0, 0, h);
  grad.addColorStop(0, 'rgba(6,14,22,0.82)');
  grad.addColorStop(1, 'rgba(6,14,22,0.55)');
  ctx.fillStyle = grad;
  ctx.fillRect(0, 0, w, h);
  ctx.fillStyle = c;
  ctx.fillRect(0, 0, w, 10);
  ctx.fillRect(0, h - 4, w, 4);
  ctx.textBaseline = 'middle';
  ctx.font = `bold ${Math.round(h * 0.36)}px ${MONO}`;
  ctx.fillText(spec.headline, 28, h * 0.36);
  ctx.fillStyle = '#eef4fa';
  ctx.font = `bold ${Math.round(h * 0.17)}px ${MONO}`;
  ctx.fillText(fit(ctx, spec.title, w - 56), 28, h * 0.75);
}

function drawTag(ctx: CanvasRenderingContext2D, w: number, h: number, state: TriageState): void {
  const c = hex(triageColors[state]);
  ctx.fillStyle = '#0a0f15';
  ctx.fillRect(0, 0, w, h);
  ctx.strokeStyle = c;
  ctx.lineWidth = 4;
  ctx.strokeRect(2, 2, w - 4, h - 4);
  ctx.fillStyle = c;
  ctx.textBaseline = 'middle';
  ctx.textAlign = 'center';
  ctx.font = `bold ${Math.round(h * 0.58)}px ${MONO}`;
  ctx.fillText('◉ INVESTIGATED', w / 2, h / 2 + 1);
}
