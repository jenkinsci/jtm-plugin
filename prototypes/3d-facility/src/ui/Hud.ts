import type { TestRun } from '../data/model';
import { isFailure } from '../data/model';
import type { SyncStatus } from '../data/triageSync';

export type HudContext = { kind: 'archive'; runCount: number } | { kind: 'run'; run: TestRun };

/** Lightweight DOM HUD. Updates only touch the DOM when a value changes. */
export class Hud {
  private readonly root: HTMLElement;
  private readonly context: HTMLElement;
  private readonly hints: HTMLElement;
  private area!: HTMLElement;
  private readonly prompt: HTMLElement;
  private readonly promptKey: HTMLElement;
  private readonly promptText: HTMLElement;
  private readonly promptLabel: HTMLElement;
  private readonly fps: HTMLElement;
  private readonly toastEl: HTMLElement;
  private toastTimer = 0;
  private triage?: HTMLElement;
  private next?: HTMLElement;
  private sync?: HTMLElement;
  private syncStatus?: SyncStatus;
  private lastArea = '';
  private lastPrompt = '';
  private fpsFrames = 0;
  private fpsTime = 0;

  constructor(parent: HTMLElement) {
    this.root = el('div', 'hud');
    this.root.innerHTML = `
      <div class="hud-panel hud-top-left" data-context></div>
      <div class="crosshair"></div>
      <div class="hud-prompt" hidden>
        <span class="key" data-key>E</span>
        <span><span data-text></span><br><span class="hud-dim" data-label></span></span>
      </div>
      <div class="hud-panel hud-bottom-right hud-dim" data-hints></div>
      <div class="hud-fps hud-dim" data-fps></div>
    `;
    parent.appendChild(this.root);
    this.context = q(this.root, '[data-context]');
    this.hints = q(this.root, '[data-hints]');
    this.prompt = q(this.root, '.hud-prompt');
    this.promptKey = q(this.root, '[data-key]');
    this.promptText = q(this.root, '[data-text]');
    this.promptLabel = q(this.root, '[data-label]');
    this.fps = q(this.root, '[data-fps]');
    // Outside the HUD root so it also shows above dialogs
    this.toastEl = el('div', 'hud-toast');
    this.toastEl.hidden = true;
    parent.appendChild(this.toastEl);
    this.setContext({ kind: 'archive', runCount: 0 });
  }

  /** Switches the top-left panel between run archive and a specific run. */
  setContext(ctx: HudContext): void {
    if (ctx.kind === 'archive') {
      this.context.innerHTML = `
        <div class="hud-title">JTM // RUN ARCHIVE</div>
        <div class="hud-row"><span class="hud-dim">RUNS</span> ${ctx.runCount}</div>
        <div class="hud-row"><span class="hud-dim">AREA</span> <span data-area>—</span></div>`;
      this.hints.textContent = 'WASD move · ←→ turn · Shift sprint · E interact · walk into a gate to enter · Esc menu';
    } else {
      const run = ctx.run;
      const failed = run.results.filter(isFailure).length;
      this.context.innerHTML = `
        <div class="hud-title">JTM // TEST FACILITY</div>
        <div class="hud-row"><span class="hud-dim">BUILD</span> #${run.buildNumber} <span class="hud-dim">${escapeHtml(run.jobName)}</span></div>
        <div class="hud-row"><span class="hud-dim">STATUS</span> <span class="st st-${run.status.toLowerCase()}">${run.status}</span>
          <span class="hud-dim">FAILED</span> <span class="st st-failed">${failed}</span>/${run.results.length}</div>
        <div class="hud-row"><span class="hud-dim">TRIAGE</span> <span data-triage>—</span></div>
        <div class="hud-row hud-next"><span class="hud-dim">NEXT</span> <span data-next>—</span></div>
        <div class="hud-row" data-sync-row hidden><span class="hud-dim">JTM</span> <span data-sync>—</span></div>
        <div class="hud-row"><span class="hud-dim">AREA</span> <span data-area>—</span></div>`;
      this.hints.innerHTML =
        'WASD move · ←→ turn · Shift sprint · E interact · Esc menu<br>' +
        '<span class="key">N</span>next failure <span class="key">M</span>map <span class="key">I</span>mark <span class="key">H</span>hub';
    }
    this.area = q(this.context, '[data-area]');
    this.triage = this.context.querySelector<HTMLElement>('[data-triage]') ?? undefined;
    this.next = this.context.querySelector<HTMLElement>('[data-next]') ?? undefined;
    this.sync = this.context.querySelector<HTMLElement>('[data-sync]') ?? undefined;
    this.lastArea = '';
    if (this.syncStatus) this.setSync(this.syncStatus);
  }

  /** Sync state of the triage with JTM (only shown when JTM is configured). */
  setSync(s: SyncStatus): void {
    this.syncStatus = s;
    if (!this.sync) return;
    (this.sync.parentElement as HTMLElement).hidden = false;
    const pending = s.pending ? ` · ${s.pending} pending` : '';
    const [cls, text] =
      s.kind === 'synced' ? ['st-passed', 'synced']
      : s.kind === 'syncing' ? ['hud-dim', `saving${pending}`]
      : s.kind === 'offline' ? ['st-blocked', `offline${pending}`]
      : ['st-failed', 'not saved'];
    this.sync.className = `sync-${s.kind}`;
    this.sync.innerHTML = `<span class="${cls}">${text}</span>`;
    this.sync.title = s.message ?? '';
  }

  /** Triage progress of the current run and the next open failure (N target). */
  setTriage(done: number, total: number, next: { id: string; name: string } | undefined): void {
    if (!this.triage || !this.next) return;
    this.triage.innerHTML = total
      ? `<span class="${done === total ? 'tr-investigated' : ''}">${done}/${total}</span> <span class="hud-dim">investigated</span>`
      : '<span class="st-passed">nothing to do</span>';
    this.next.innerHTML = next
      ? `<span class="st-failed">${escapeHtml(next.id)}</span> ${escapeHtml(next.name)}`
      : '<span class="hud-dim">—</span>';
  }

  /** Short message at the top centre. */
  toast(html: string, ms = 3500): void {
    this.toastEl.innerHTML = html;
    this.toastEl.hidden = false;
    clearTimeout(this.toastTimer);
    this.toastTimer = window.setTimeout(() => (this.toastEl.hidden = true), ms);
  }

  setVisible(v: boolean): void {
    this.root.hidden = !v;
  }

  setArea(name: string): void {
    if (name === this.lastArea) return;
    this.lastArea = name;
    this.area.textContent = name;
  }

  setPrompt(p: { key: string; text: string; label: string } | undefined): void {
    const sig = p ? `${p.key}|${p.text}|${p.label}` : '';
    if (sig === this.lastPrompt) return;
    this.lastPrompt = sig;
    this.prompt.hidden = !p;
    if (p) {
      this.promptKey.textContent = p.key;
      this.promptText.textContent = p.text;
      this.promptLabel.textContent = p.label;
    }
  }

  tickFps(dt: number): void {
    this.fpsFrames++;
    this.fpsTime += dt;
    if (this.fpsTime >= 0.5) {
      this.fps.textContent = `${Math.round(this.fpsFrames / this.fpsTime)} fps`;
      this.fpsFrames = 0;
      this.fpsTime = 0;
    }
  }
}

export function el<K extends keyof HTMLElementTagNameMap>(tag: K, cls?: string): HTMLElementTagNameMap[K] {
  const e = document.createElement(tag);
  if (cls) e.className = cls;
  return e;
}

export function q<T extends HTMLElement = HTMLElement>(root: ParentNode, sel: string): T {
  const e = root.querySelector<T>(sel);
  if (!e) throw new Error(`Missing element ${sel}`);
  return e;
}

export function escapeHtml(s: string): string {
  return s.replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]!);
}
