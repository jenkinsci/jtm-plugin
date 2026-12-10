import { formatWhen } from '../data/format';
import type { RunStatus, TestRunSummary } from '../data/model';
import { el, escapeHtml, q } from './Hud';

type StatusFilter = 'ALL' | RunStatus;

/**
 * Run archive list: search + status filter + keyboard navigation.
 * Scales to any number of runs; the 3D gates only show the latest few.
 */
export class RunSelector {
  private readonly root: HTMLElement;
  private readonly list: HTMLElement;
  private readonly search: HTMLInputElement;
  private readonly chips: HTMLElement;
  private runs: TestRunSummary[] = [];
  private visible: TestRunSummary[] = [];
  private selected = 0;
  private status: StatusFilter = 'ALL';
  onPick: (id: string) => void = () => {};
  onClose: () => void = () => {};

  constructor(parent: HTMLElement) {
    this.root = el('div', 'diag runsel runarchive');
    this.root.hidden = true;
    this.root.innerHTML = `
      <div class="diag-window runsel-window" role="dialog" aria-modal="true" aria-label="Run archive">
        <div class="diag-head">
          <span class="diag-brand">RUN ARCHIVE</span>
          <button class="diag-close" type="button" title="Close (Esc)">✕ <span class="key">Esc</span></button>
        </div>
        <div class="runsel-bar">
          <input type="search" class="runsel-search" placeholder="Search job, branch or #build…" spellcheck="false" />
          <div class="runsel-chips" data-chips></div>
        </div>
        <div class="runsel-list" data-list role="listbox"></div>
        <div class="runsel-foot hud-dim"><span class="key">↑</span><span class="key">↓</span> select · <span class="key">Enter</span> enter run · <span class="key">Esc</span> close</div>
      </div>`;
    parent.appendChild(this.root);
    this.list = q(this.root, '[data-list]');
    this.search = q<HTMLInputElement>(this.root, '.runsel-search');
    this.chips = q(this.root, '[data-chips]');

    q(this.root, '.diag-close').addEventListener('click', () => this.onClose());
    this.search.addEventListener('input', () => this.refresh());
    this.chips.addEventListener('click', (e) => {
      const b = (e.target as HTMLElement).closest<HTMLElement>('[data-status]');
      if (!b) return;
      this.status = b.dataset.status as StatusFilter;
      this.refresh();
    });
    this.list.addEventListener('click', (e) => {
      const row = (e.target as HTMLElement).closest<HTMLElement>('[data-run]');
      if (row) this.onPick(row.dataset.run!);
    });
    this.root.addEventListener('keydown', (e) => {
      if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
        e.preventDefault();
        this.move(e.key === 'ArrowDown' ? 1 : -1);
      } else if (e.key === 'Enter') {
        const run = this.visible[this.selected];
        if (run) this.onPick(run.id);
      }
    });
  }

  get isOpen(): boolean {
    return !this.root.hidden;
  }

  open(runs: TestRunSummary[]): void {
    this.runs = runs;
    this.root.hidden = false;
    this.search.value = '';
    this.selected = 0;
    this.refresh();
    // Focus after the current key event: otherwise the "E" that opened the
    // archive is typed into the search field.
    setTimeout(() => this.search.focus(), 0);
  }

  close(): void {
    this.root.hidden = true;
    this.search.blur();
  }

  private refresh(): void {
    const statuses: StatusFilter[] = ['ALL', 'FAILED', 'PASSED', 'RUNNING', 'ABORTED'];
    const counts = (s: StatusFilter) => (s === 'ALL' ? this.runs.length : this.runs.filter((r) => r.status === s).length);
    this.chips.innerHTML = statuses
      .map(
        (s) =>
          `<button type="button" data-status="${s}" class="${s === this.status ? 'active' : ''}">${s.toLowerCase()} <span class="hud-dim">${counts(s)}</span></button>`,
      )
      .join('');

    const terms = this.search.value.trim().toLowerCase().split(/\s+/).filter(Boolean);
    this.visible = this.runs.filter((r) => {
      if (this.status !== 'ALL' && r.status !== this.status) return false;
      const hay = `${r.jobName} ${r.branch ?? ''} #${r.buildNumber} ${r.name} ${r.environment ?? ''}`.toLowerCase();
      return terms.every((t) => hay.includes(t));
    });
    this.selected = Math.min(this.selected, Math.max(0, this.visible.length - 1));
    this.list.innerHTML =
      this.visible.map((r, i) => this.row(r, i)).join('') || '<div class="logv-msg hud-dim">No runs match.</div>';
  }

  private row(r: TestRunSummary, i: number): string {
    const c = r.counts;
    const pct = (n: number) => (c.total ? (n / c.total) * 100 : 0);
    return `
      <div class="runsel-row ${i === this.selected ? 'sel' : ''}" data-run="${escapeHtml(r.id)}" role="option">
        <span class="badge st-bg-${r.status.toLowerCase()}">${r.status}</span>
        <span class="runsel-build">#${r.buildNumber}</span>
        <span class="runsel-job">${escapeHtml(r.jobName)}<br><span class="hud-dim">${escapeHtml(r.branch ?? '')} · ${escapeHtml(r.name)}</span></span>
        <span class="runsel-when hud-dim">${escapeHtml(formatWhen(r.startedAt))}<br>${escapeHtml(duration(r))}</span>
        <span class="runsel-counts">
          <span class="${c.failed ? 'st-failed' : 'hud-dim'}">${c.failed} failed</span>
          <span class="bar"><i class="p" style="width:${pct(c.passed)}%"></i><i class="f" style="width:${pct(c.failed)}%"></i><i class="s" style="width:${pct(c.skipped)}%"></i><i class="r" style="width:${pct(c.pending)}%"></i></span>
          <span class="hud-dim">${c.passed}/${c.total} passed</span>
        </span>
      </div>`;
  }

  private move(delta: number): void {
    if (!this.visible.length) return;
    this.selected = (this.selected + delta + this.visible.length) % this.visible.length;
    this.list.querySelectorAll('.runsel-row').forEach((row, i) => row.classList.toggle('sel', i === this.selected));
    this.list.querySelectorAll('.runsel-row')[this.selected]?.scrollIntoView({ block: 'nearest' });
  }
}

function duration(r: TestRunSummary): string {
  if (!r.finishedAt) return 'in progress';
  const s = Math.round((Date.parse(r.finishedAt) - Date.parse(r.startedAt)) / 1000);
  return s < 60 ? `${s} s` : `${Math.floor(s / 60)} m ${s % 60} s`;
}
