import type { TriageState } from '../data/model';
import type { FacilityMap, MapMarker } from '../levels/RunLevel';
import { hex, statusColors, triageColors } from '../world/materials';
import { el, escapeHtml, q } from './Hud';

export interface MapView {
  map: FacilityMap;
  player: { x: number; z: number; heading: number };
  triageOf(id: string): TriageState;
  commentOf(id: string): string;
  /** Id of the N target (highlighted). */
  nextId?: string;
  /** Where the N target is (overflow failures sit at their sector console). */
  nextPos?: { x: number; z: number };
  title: string;
  progress: { done: number; total: number };
}

const PAD = 28;
const HIT_PX = 14;

/**
 * Top-down map of the current run (key M). North (−Z) is up. Failures are
 * coloured by triage state, the next open failure is ringed. Clicking a
 * failure or console teleports there.
 */
export class MapOverlay {
  private readonly root: HTMLElement;
  private readonly canvas: HTMLCanvasElement;
  private readonly title: HTMLElement;
  private readonly tip: HTMLElement;
  private view?: MapView;
  /** World → canvas (CSS px) transform of the last draw. */
  private toPx = (x: number, z: number): [number, number] => [x, z];
  private hovered?: MapMarker;
  onPick: (id: string) => void = () => {};
  onClose: () => void = () => {};

  constructor(parent: HTMLElement) {
    this.root = el('div', 'diag mapov');
    this.root.hidden = true;
    this.root.innerHTML = `
      <div class="diag-window map-window" role="dialog" aria-modal="true" aria-label="Facility map">
        <div class="diag-head">
          <span class="diag-brand" data-title>MAP</span>
          <span class="map-legend">
            <i style="--c:${hex(triageColors.NOT_INVESTIGATED)}"></i>open
            <i style="--c:${hex(triageColors.INVESTIGATED)}"></i>investigated
            <i class="sq" style="--c:${hex(statusColors.RUNNING)}"></i>console
            <i class="ring"></i>next
          </span>
          <button class="diag-close" type="button" title="Close (M / Esc)">✕ <span class="key">M</span></button>
        </div>
        <div class="map-body"><canvas></canvas><div class="map-tip" hidden></div></div>
        <div class="runsel-foot hud-dim">click a marker to go there · <span class="key">Enter</span> go to next open failure · <span class="key">M</span>/<span class="key">Esc</span> close</div>
      </div>`;
    parent.appendChild(this.root);
    this.canvas = q<HTMLCanvasElement>(this.root, 'canvas');
    this.title = q(this.root, '[data-title]');
    this.tip = q(this.root, '.map-tip');
    q(this.root, '.diag-close').addEventListener('click', () => this.onClose());
    this.canvas.addEventListener('mousemove', (e) => this.hover(e));
    this.canvas.addEventListener('mouseleave', () => this.setHover(undefined));
    this.canvas.addEventListener('click', (e) => {
      const m = this.hit(e);
      if (m && m.kind !== 'exit') this.onPick(m.id);
    });
    this.root.addEventListener('keydown', (e) => {
      if (e.key === 'Enter' && this.view?.nextId) this.onPick(this.view.nextId);
    });
    window.addEventListener('resize', () => this.isOpen && this.draw());
  }

  get isOpen(): boolean {
    return !this.root.hidden;
  }

  open(view: MapView): void {
    this.view = view;
    this.root.hidden = false;
    this.title.textContent = `MAP · ${view.title.toUpperCase()} · ${view.progress.done}/${view.progress.total} INVESTIGATED`;
    this.setHover(undefined);
    this.draw();
    this.root.tabIndex = -1;
    this.root.focus();
  }

  close(): void {
    this.root.hidden = true;
  }

  private draw(): void {
    const v = this.view;
    if (!v) return;
    const body = this.canvas.parentElement!;
    const cssW = body.clientWidth;
    const cssH = body.clientHeight;
    const dpr = window.devicePixelRatio || 1;
    this.canvas.width = Math.round(cssW * dpr);
    this.canvas.height = Math.round(cssH * dpr);
    this.canvas.style.width = `${cssW}px`;
    this.canvas.style.height = `${cssH}px`;
    const ctx = this.canvas.getContext('2d')!;
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, cssW, cssH);

    const { areas, markers } = v.map;
    const minX = Math.min(...areas.map((a) => a.minX));
    const maxX = Math.max(...areas.map((a) => a.maxX));
    const minZ = Math.min(...areas.map((a) => a.minZ));
    const maxZ = Math.max(...areas.map((a) => a.maxZ));
    const scale = Math.min((cssW - 2 * PAD) / (maxX - minX), (cssH - 2 * PAD) / (maxZ - minZ));
    const ox = (cssW - (maxX - minX) * scale) / 2;
    const oy = (cssH - (maxZ - minZ) * scale) / 2;
    this.toPx = (x, z) => [ox + (x - minX) * scale, oy + (z - minZ) * scale];

    // Rooms
    for (const a of areas) {
      const [x1, y1] = this.toPx(a.minX, a.minZ);
      const [x2, y2] = this.toPx(a.maxX, a.maxZ);
      ctx.fillStyle = 'rgba(42, 212, 255, 0.05)';
      ctx.fillRect(x1, y1, x2 - x1, y2 - y1);
      ctx.strokeStyle = 'rgba(42, 212, 255, 0.45)';
      ctx.lineWidth = 1.5;
      ctx.strokeRect(x1 + 0.5, y1 + 0.5, x2 - x1 - 1, y2 - y1 - 1);
      const name = a.name.replace(/^Sector: /, '');
      if (a.name === 'Main Corridor') continue;
      ctx.fillStyle = '#7d8a99';
      ctx.font = `600 ${Math.max(10, Math.min(13, scale * 0.9))}px Inter, system-ui, sans-serif`;
      ctx.textBaseline = 'top';
      ctx.fillText(clip(ctx, name.toUpperCase(), x2 - x1 - 10), x1 + 5, y1 + 4);
    }

    // Markers
    const r = Math.max(4, Math.min(8, scale * 0.45));
    for (const m of markers) {
      const [x, y] = this.toPx(m.x, m.z);
      if (m.kind === 'failure') {
        ctx.fillStyle = hex(triageColors[v.triageOf(m.id)]);
        ctx.beginPath();
        ctx.arc(x, y, r, 0, Math.PI * 2);
        ctx.fill();
      } else if (m.kind === 'console') {
        ctx.fillStyle = hex(statusColors.RUNNING);
        ctx.fillRect(x - r * 0.8, y - r * 0.8, r * 1.6, r * 1.6);
        const open = (m.overflow ?? []).filter((id) => v.triageOf(id) === 'NOT_INVESTIGATED').length;
        if (m.overflow?.length) {
          ctx.fillStyle = open ? hex(triageColors.NOT_INVESTIGATED) : hex(triageColors.INVESTIGATED);
          ctx.font = `bold 11px ui-monospace, monospace`;
          ctx.textBaseline = 'middle';
          ctx.fillText(`+${m.overflow.length}`, x + r + 3, y);
        }
      } else {
        ctx.strokeStyle = hex(statusColors.RUNNING);
        ctx.lineWidth = 2;
        ctx.strokeRect(x - r * 1.4, y - r * 0.5, r * 2.8, r);
      }
      if (m === this.hovered) {
        ctx.strokeStyle = '#ffffff';
        ctx.lineWidth = 2;
        ctx.beginPath();
        ctx.arc(x, y, r + 3, 0, Math.PI * 2);
        ctx.stroke();
      }
    }

    // Next target
    if (v.nextPos) {
      const [x, y] = this.toPx(v.nextPos.x, v.nextPos.z);
      ctx.strokeStyle = '#ffffff';
      ctx.lineWidth = 2;
      ctx.setLineDash([4, 3]);
      ctx.beginPath();
      ctx.arc(x, y, r + 7, 0, Math.PI * 2);
      ctx.stroke();
      ctx.setLineDash([]);
    }

    // Player: arrow pointing along the view direction (-sin yaw, -cos yaw)
    const [px, py] = this.toPx(v.player.x, v.player.z);
    const a = Math.atan2(-Math.cos(v.player.heading), -Math.sin(v.player.heading)); // canvas angle (y down = +Z)
    ctx.save();
    ctx.translate(px, py);
    ctx.rotate(a);
    ctx.fillStyle = '#ffffff';
    ctx.shadowColor = 'rgba(42, 212, 255, 0.9)';
    ctx.shadowBlur = 8;
    ctx.beginPath();
    ctx.moveTo(11, 0);
    ctx.lineTo(-7, 7);
    ctx.lineTo(-3, 0);
    ctx.lineTo(-7, -7);
    ctx.closePath();
    ctx.fill();
    ctx.restore();
  }

  private hit(e: MouseEvent): MapMarker | undefined {
    const rect = this.canvas.getBoundingClientRect();
    const mx = e.clientX - rect.left;
    const my = e.clientY - rect.top;
    let best: MapMarker | undefined;
    let bestD = HIT_PX;
    for (const m of this.view?.map.markers ?? []) {
      const [x, y] = this.toPx(m.x, m.z);
      const d = Math.hypot(x - mx, y - my);
      if (d < bestD) {
        best = m;
        bestD = d;
      }
    }
    return best;
  }

  private hover(e: MouseEvent): void {
    this.setHover(this.hit(e), e);
  }

  private setHover(m: MapMarker | undefined, e?: MouseEvent): void {
    const changed = m !== this.hovered;
    this.hovered = m;
    this.canvas.style.cursor = m && m.kind !== 'exit' ? 'pointer' : 'default';
    if (m && e && this.view) {
      const rect = this.canvas.getBoundingClientRect();
      const state = m.kind === 'failure' ? ` · ${this.view.triageOf(m.id).toLowerCase().replace('_', ' ')}` : '';
      const note = m.kind === 'failure' ? this.view.commentOf(m.id) : '';
      this.tip.innerHTML = `${escapeHtml(m.kind === 'failure' ? m.id : '')} ${escapeHtml(m.label)}<span class="hud-dim">${state}</span>${
        note ? `<div class="testlist-note map-note">✎ ${escapeHtml(note)}</div>` : ''
      }`;
      this.tip.style.left = `${e.clientX - rect.left + 14}px`;
      this.tip.style.top = `${e.clientY - rect.top + 10}px`;
      this.tip.hidden = false;
    } else this.tip.hidden = true;
    if (changed) this.draw();
  }
}

function clip(ctx: CanvasRenderingContext2D, text: string, max: number): string {
  if (max <= 0) return '';
  if (ctx.measureText(text).width <= max) return text;
  let t = text;
  while (t.length > 1 && ctx.measureText(t + '…').width > max) t = t.slice(0, -1);
  return t + '…';
}
