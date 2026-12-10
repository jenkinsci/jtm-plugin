import { formatDuration } from '../data/format';
import { logFilesOf, screenshotsOf, type Attachment, type TestCaseResult, type TriageState } from '../data/model';
import { noteLinks } from '../data/noteLinks';
import { el, escapeHtml, q } from './Hud';
import { LogViewer, type LoadText, type LogTab } from './LogViewer';

/**
 * Plain HTML diagnostics view for one test result.
 * Layout follows the priority list: name → status → summary →
 * expected/actual → error message → screenshot → stack trace → logs.
 * A section bar in the header jumps straight to screenshot / logs / stack.
 * Everything important is on the first screen without clicking.
 * With screenshots (typical for e2e tests) the view becomes two columns:
 * textual diagnosis left, screenshot right.
 */
export class DiagnosticsOverlay {
  private readonly root: HTMLElement;
  private readonly body: HTMLElement;
  private readonly lightbox: HTMLElement;
  private readonly lightboxImg: HTMLImageElement;
  private readonly lightboxCaption: HTMLElement;
  private shots: Attachment[] = [];
  private shotIndex = 0;
  private readonly logs: LogViewer;
  private readonly nav: HTMLElement;
  private readonly triageBar: HTMLElement;
  private shown?: TestCaseResult;
  onClose: () => void = () => {};
  /** User picked a triage state (buttons; key I is handled by main). */
  onTriage: (state: TriageState) => void = () => {};
  /** "Next open failure" button (key N is handled by main). */
  onNext: () => void = () => {};
  /** Triage note edited (every keystroke; storing is cheap). */
  onComment: (text: string) => void = () => {};
  private readonly comment: HTMLTextAreaElement;
  private readonly context: HTMLElement;
  private readonly links: HTMLElement;
  /** Click on a same-error failure. */
  onOpenSimilar: (testCaseId: string) => void = () => {};
  /** "Apply to all" for the same-error cluster. */
  onApplySimilar: () => void = () => {};

  constructor(parent: HTMLElement, loadText: LoadText) {
    this.logs = new LogViewer(loadText);
    this.root = el('div', 'diag');
    this.root.hidden = true;
    this.root.innerHTML = `
      <div class="diag-window" role="dialog" aria-modal="true" aria-label="Test diagnostics">
        <div class="diag-head">
          <span class="diag-brand">DIAGNOSTIC TERMINAL</span>
          <nav class="diag-nav" data-nav></nav>
          <button class="diag-close" type="button" title="Close (E / Esc)">✕ <span class="key">E</span></button>
        </div>
        <div class="diag-triage" data-triage-bar>
          <span class="hud-dim">TRIAGE</span>
          <div class="seg" role="radiogroup" aria-label="Triage state">
            <button type="button" data-triage="NOT_INVESTIGATED">not investigated</button>
            <button type="button" data-triage="INVESTIGATED">investigated <span class="key">I</span></button>
          </div>
          <span class="hud-dim diag-triage-note"><span class="key">⇧I</span> mark + next</span>
          <span class="hud-dim diag-triage-note" title="Triage never changes the test result">result stays as is</span>
          <button type="button" class="diag-next" data-next>next open failure <span class="key">N</span></button>
          <label class="diag-comment">
            <span class="hud-dim">CAUSE / NOTE <span class="key">C</span></span>
            <textarea rows="2" spellcheck="false" placeholder="What is the cause? Ticket, fix, next step … (marks the failure as investigated · Esc / Ctrl+Enter to leave the field)"></textarea>
          </label>
          <div class="diag-links" data-links></div>
          <div class="diag-context" data-context></div>
        </div>
        <div class="diag-body" data-body></div>
      </div>
      <div class="lightbox" hidden title="Click or Esc to close">
        <img alt="" />
        <div class="lightbox-caption" data-lb-caption></div>
      </div>`;
    parent.appendChild(this.root);
    this.body = q(this.root, '[data-body]');
    this.nav = q(this.root, '[data-nav]');
    this.triageBar = q(this.root, '[data-triage-bar]');
    this.comment = q<HTMLTextAreaElement>(this.triageBar, 'textarea');
    this.context = q(this.triageBar, '[data-context]');
    this.links = q(this.triageBar, '[data-links]');
    this.comment.addEventListener('input', () => {
      this.renderLinks();
      this.onComment(this.comment.value);
    });
    this.comment.addEventListener('keydown', (e) => {
      if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) this.comment.blur();
    });
    this.triageBar.addEventListener('click', (e) => {
      const t = e.target as HTMLElement;
      const b = t.closest<HTMLElement>('[data-triage]');
      const sim = t.closest<HTMLElement>('[data-similar]');
      if (b) this.onTriage(b.dataset.triage as TriageState);
      else if (t.closest('[data-next]')) this.onNext();
      else if (sim) this.onOpenSimilar(sim.dataset.similar!);
      else if (t.closest('[data-apply-similar]')) this.onApplySimilar();
    });
    this.nav.addEventListener('click', (e) => {
      const b = (e.target as HTMLElement).closest<HTMLElement>('[data-goto]');
      if (b) this.scrollTo(b.dataset.goto!);
    });
    this.lightbox = q(this.root, '.lightbox');
    this.lightboxImg = q<HTMLImageElement>(this.lightbox, 'img');
    this.lightboxCaption = q(this.lightbox, '[data-lb-caption]');

    q(this.root, '.diag-close').addEventListener('click', () => this.onClose());
    this.lightbox.addEventListener('click', () => this.closeLightbox());
    this.body.addEventListener('click', (e) => {
      const t = e.target as HTMLElement;
      const thumb = t.closest<HTMLElement>('[data-shot]');
      if (thumb) return this.showShot(Number(thumb.dataset.shot));
      if (t.closest('[data-shot-main]')) this.openLightbox();
    });
  }

  get isOpen(): boolean {
    return !this.root.hidden;
  }

  /** The result currently shown. */
  get current(): TestCaseResult | undefined {
    return this.isOpen ? this.shown : undefined;
  }

  /** Shows the triage state; undefined hides the control (not a failure). */
  setTriage(state: TriageState | undefined): void {
    this.triageBar.classList.toggle('no-triage', !state);
    this.triageBar.querySelectorAll<HTMLElement>('[data-triage]').forEach((b) => {
      const on = b.dataset.triage === state;
      b.classList.toggle('active', on);
      b.setAttribute('aria-checked', String(on));
    });
    this.root.querySelector('.diag-window')!.setAttribute('data-triage-state', state ?? '');
  }

  /**
   * Context line: position in the N route and failures with the same error
   * (each with its triage state), so one cause is analysed once.
   */
  setContext(ctx: DiagnosticsContext | undefined): void {
    if (!ctx) {
      this.context.innerHTML = '';
      return;
    }
    const sim = ctx.similar;
    const chips = sim
      .map((s) => `<button type="button" class="sim tri-${s.state.toLowerCase()}" data-similar="${escapeHtml(s.id)}" title="${escapeHtml(s.name)}">${escapeHtml(s.id)}</button>`)
      .join('');
    const apply = ctx.apply
      ? `<button type="button" class="diag-apply" data-apply-similar ${ctx.apply.enabled ? '' : 'disabled'} title="${escapeHtml(ctx.apply.title)}">${escapeHtml(ctx.apply.label)}</button>`
      : '';
    this.context.innerHTML = `
      <span class="hud-dim">${escapeHtml(ctx.position)}</span>
      ${sim.length ? `<span class="diag-same">same error in <b>${sim.length}</b> more:</span> ${chips} ${apply}` : '<span class="hud-dim">· unique error</span>'}`;
  }

  /** Puts the cursor into the note field (key C). */
  focusComment(): void {
    if (this.triageBar.classList.contains('no-triage')) return;
    // After the key event, so the "c" is not typed into the field
    setTimeout(() => {
      this.comment.focus();
      this.comment.setSelectionRange(this.comment.value.length, this.comment.value.length);
    }, 0);
  }

  /** Links of the note as clickable chips (open in a new tab). */
  private renderLinks(): void {
    this.links.replaceChildren(
      ...noteLinks(this.comment.value).map((l) => {
        const a = document.createElement('a');
        a.className = 'diag-link';
        a.href = l.url;
        a.target = '_blank';
        a.rel = 'noopener noreferrer';
        a.title = l.url;
        a.textContent = l.label;
        return a;
      }),
    );
  }

  open(r: TestCaseResult, triage?: TriageState, comment = ''): void {
    this.shown = r;
    this.setTriage(triage);
    this.comment.value = comment;
    this.renderLinks();
    this.comment.blur();
    this.shots = screenshotsOf(r);
    this.shotIndex = 0;
    const status = r.status.toLowerCase();
    const hasShots = this.shots.length > 0;
    const section = (title: string, content: string | undefined, cls = '') =>
      content ? `<section class="diag-sec"><h3>${title}</h3><pre class="${cls}">${escapeHtml(content)}</pre></section>` : '';

    const compare =
      r.expected !== undefined || r.actual !== undefined
        ? `<div class="diag-compare ${hasShots ? 'stacked' : ''}">
             <div><h3>Expected</h3><pre class="exp">${escapeHtml(r.expected ?? '—')}</pre></div>
             <div><h3>Actual</h3><pre class="act">${escapeHtml(r.actual ?? '—')}</pre></div>
           </div>`
        : '';

    const diagnosis = `${compare}${section('Error message', r.errorMessage)}`;

    const logTabs: LogTab[] = [
      ...(r.log ? [{ label: 'Test output', text: r.log }] : []),
      ...logFilesOf(r).map((a) => ({ label: a.name, caption: a.caption, url: a.url })),
    ];
    const sections: Array<[string, string]> = [['overview', 'Overview']];
    if (hasShots) sections.push(['screenshot', `Screenshot${this.shots.length > 1 ? ` (${this.shots.length})` : ''}`]);
    if (r.stackTrace) sections.push(['stack', 'Stack trace']);
    if (logTabs.length) sections.push(['logs', `Logs (${logTabs.length})`]);
    this.nav.innerHTML = sections
      .map(([id, label]) => `<button type="button" data-goto="${id}">${label}${id === 'logs' ? ' <span class="key">L</span>' : ''}</button>`)
      .join('');

    this.body.innerHTML = `
      <div class="diag-title" data-sec="overview">
        <span class="badge st-bg-${status}">${r.status}</span>
        <h2>${escapeHtml(r.name)}</h2>
      </div>
      <div class="diag-meta hud-dim">${escapeHtml(r.testCaseId)} · ${escapeHtml(r.group)} · ${formatDuration(r.durationMs)}${renderHistory(r)}</div>
      ${r.summary ? `<p class="diag-summary">${escapeHtml(r.summary)}</p>` : ''}
      ${
        hasShots
          ? `<div class="diag-split">
               <div class="diag-col">${diagnosis}</div>
               <div class="diag-col">${this.renderShots()}</div>
             </div>`
          : diagnosis
      }
      <div data-sec="stack">${section('Stack trace', r.stackTrace, 'stack')}</div>
      ${logTabs.length ? '<section class="diag-sec" data-sec="logs"><h3>Logs</h3><div data-logs></div></section>' : ''}
      ${r.status === 'PASSED' ? '<p class="diag-summary ok">All assertions passed.</p>' : ''}
    `;
    if (hasShots) this.showShot(0);
    if (logTabs.length) {
      q(this.body, '[data-logs]').appendChild(this.logs.root);
      this.logs.show(logTabs);
    }
    this.root.hidden = false;
    this.body.scrollTop = 0;
  }

  close(): void {
    this.closeLightbox();
    this.root.hidden = true;
  }

  /** Esc handling: closes the enlarged screenshot first. Returns true if consumed. */
  handleEscape(): boolean {
    // First Esc leaves the note field (it is saved while typing), the next one closes
    if (document.activeElement === this.comment) {
      this.comment.blur();
      return true;
    }
    if (this.lightbox.hidden) return false;
    this.closeLightbox();
    return true;
  }

  /** Scrolls the body to a section: overview | screenshot | stack | logs. */
  scrollTo(id: string): void {
    const target = this.body.querySelector<HTMLElement>(`[data-sec="${id}"]`);
    if (target) this.body.scrollTo({ top: target.offsetTop - 12, behavior: 'smooth' });
  }

  /** Switch screenshot (←/→). */
  step(delta: number): void {
    if (this.shots.length < 2) return;
    this.showShot((this.shotIndex + delta + this.shots.length) % this.shots.length);
  }

  private renderShots(): string {
    const thumbs =
      this.shots.length > 1
        ? `<div class="shot-thumbs">${this.shots
            .map(
              (s, i) =>
                `<button type="button" class="shot-thumb" data-shot="${i}" title="${escapeHtml(s.caption ?? s.name)}">
                   <img src="${escapeHtml(s.url)}" alt="" loading="lazy" />
                 </button>`,
            )
            .join('')}</div>`
        : '';
    return `
      <section class="diag-sec" data-sec="screenshot">
        <h3>Screenshot</h3>
        <figure class="shot">
          <button type="button" class="shot-main" data-shot-main title="Click to enlarge">
            <img data-shot-img alt="" />
            <span class="shot-missing" hidden>Screenshot not available</span>
          </button>
          <figcaption><span data-shot-caption></span><span class="hud-dim">${
            this.shots.length > 1 ? '← → switch · ' : ''
          }click to enlarge</span></figcaption>
        </figure>
        ${thumbs}
      </section>`;
  }

  private showShot(i: number): void {
    const shot = this.shots[i];
    if (!shot) return;
    this.shotIndex = i;
    const img = q<HTMLImageElement>(this.body, '[data-shot-img]');
    const missing = q(this.body, '.shot-missing');
    img.hidden = false;
    missing.hidden = true;
    img.onerror = () => {
      img.hidden = true;
      missing.hidden = false;
    };
    img.src = shot.url;
    img.alt = shot.caption ?? shot.name;
    const n = this.shots.length > 1 ? ` (${i + 1}/${this.shots.length})` : '';
    q(this.body, '[data-shot-caption]').textContent = (shot.caption ?? shot.name) + n;
    this.body.querySelectorAll<HTMLElement>('[data-shot]').forEach((t) => {
      t.classList.toggle('active', Number(t.dataset.shot) === i);
    });
    if (!this.lightbox.hidden) this.syncLightbox();
  }

  private openLightbox(): void {
    if (!this.shots.length) return;
    this.syncLightbox();
    this.lightbox.hidden = false;
  }

  private syncLightbox(): void {
    const shot = this.shots[this.shotIndex];
    this.lightboxImg.src = shot.url;
    this.lightboxImg.alt = shot.caption ?? shot.name;
    this.lightboxCaption.textContent = shot.caption ?? shot.name;
  }

  private closeLightbox(): void {
    this.lightbox.hidden = true;
  }
}

/** Last builds as coloured pips, oldest left, so "flaky or new?" is visible at a glance. */
function renderHistory(r: TestCaseResult): string {
  if (!r.history?.length) return '';
  const pips = [...r.history]
    .reverse()
    .map((h) => `<span class="pip st-bg-${h.status.toLowerCase()}" title="#${h.buildNumber}: ${h.status}"></span>`)
    .join('');
  return ` · <span class="history" title="Previous builds, oldest → newest">history ${pips}<span class="pip now st-bg-${r.status.toLowerCase()}" title="this build: ${r.status}"></span></span>`;
}

export interface DiagnosticsContext {
  /** e.g. "failure 3 of 22 · 19 open". */
  position: string;
  similar: Array<{ id: string; name: string; state: TriageState }>;
  apply?: { label: string; title: string; enabled: boolean };
}
