import { formatDuration } from '../data/format';
import { isFailure, type TestCaseResult, type TestResultStatus, type TriageState } from '../data/model';
import { el, escapeHtml, q } from './Hud';

type Filter = 'ALL' | 'OPEN' | 'FAILED' | 'PASSED' | 'SKIPPED' | 'PENDING';
const FILTERS: Filter[] = ['ALL', 'OPEN', 'FAILED', 'PASSED', 'SKIPPED', 'PENDING'];
const TRIAGE_LABEL: Record<TriageState, string> = { NOT_INVESTIGATED: 'open', INVESTIGATED: 'investigated' };

function bucket(s: TestResultStatus): Filter {
  if (s === 'FAILED' || s === 'BLOCKED') return 'FAILED';
  if (s === 'PASSED' || s === 'FALSE_POSITIVE') return 'PASSED';
  if (s === 'SKIPPED') return 'SKIPPED';
  return 'PENDING';
}

/**
 * Result list for a sector or the whole run: search, status filter, keyboard.
 * Keeps its filter and selection while a diagnostics view opened from it is
 * shown, so working through many failures is list → details → list → …
 */
export class TestList {
  private readonly root: HTMLElement;
  private readonly title: HTMLElement;
  private readonly list: HTMLElement;
  private readonly search: HTMLInputElement;
  private readonly chips: HTMLElement;
  private results: TestCaseResult[] = [];
  private visible: TestCaseResult[] = [];
  private selected = 0;
  private filter: Filter = 'ALL';
  onPick: (r: TestCaseResult) => void = () => {};
  onClose: () => void = () => {};
  /** Triage state of a failure (undefined: no triage, e.g. outside a run). */
  triageOf: (r: TestCaseResult) => TriageState | undefined = () => undefined;
  /** Triage note of a failure ('' if none). */
  commentOf: (r: TestCaseResult) => string = () => '';
  /** Number of failures with the same error (incl. this one; 0/1 = unique). */
  sameErrorCount: (r: TestCaseResult) => number = () => 0;
  /** Set when a triage report can be made (inside a run). */
  onReport?: () => void;
  /** Selects this test on the next refresh (keeps the list in step with N in details). */
  private focusId?: string;
  private readonly reportBtn: HTMLButtonElement;

  constructor(parent: HTMLElement) {
    this.root = el('div', 'diag runsel testlist');
    this.root.hidden = true;
    this.root.innerHTML = `
      <div class="diag-window runsel-window" role="dialog" aria-modal="true" aria-label="Results">
        <div class="diag-head">
          <span class="diag-brand" data-title>RESULTS</span>
          <button type="button" class="diag-next testlist-report" data-report title="Markdown, grouped by error – for a ticket or chat">copy triage report</button>
          <button class="diag-close" type="button" title="Close (Esc)">✕ <span class="key">Esc</span></button>
        </div>
        <div class="runsel-bar">
          <input type="search" class="runsel-search" placeholder="Search test name, id or error…" spellcheck="false" />
          <div class="runsel-chips" data-chips></div>
        </div>
        <div class="runsel-list" data-list role="listbox"></div>
        <div class="runsel-foot hud-dim"><span class="key">↑</span><span class="key">↓</span> select · <span class="key">Enter</span> open · <span class="key">Esc</span> close</div>
      </div>`;
    parent.appendChild(this.root);
    this.title = q(this.root, '[data-title]');
    this.list = q(this.root, '[data-list]');
    this.search = q<HTMLInputElement>(this.root, '.runsel-search');
    this.chips = q(this.root, '[data-chips]');

    q(this.root, '.diag-close').addEventListener('click', () => this.onClose());
    this.reportBtn = q<HTMLButtonElement>(this.root, '[data-report]');
    this.reportBtn.addEventListener('click', () => this.onReport?.());
    this.search.addEventListener('input', () => {
      this.selected = 0;
      this.refresh();
    });
    this.chips.addEventListener('click', (e) => {
      const b = (e.target as HTMLElement).closest<HTMLElement>('[data-filter]');
      if (!b) return;
      this.filter = b.dataset.filter as Filter;
      this.selected = 0;
      this.refresh();
    });
    this.list.addEventListener('click', (e) => {
      const row = (e.target as HTMLElement).closest<HTMLElement>('[data-i]');
      if (!row) return;
      this.selected = Number(row.dataset.i);
      this.onPick(this.visible[this.selected]);
    });
    this.root.addEventListener('keydown', (e) => {
      if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
        e.preventDefault();
        this.move(e.key === 'ArrowDown' ? 1 : -1);
      } else if (e.key === 'Enter') {
        const r = this.visible[this.selected];
        if (r) this.onPick(r);
      }
    });
  }

  get isOpen(): boolean {
    return !this.root.hidden;
  }

  /** Opens with fresh filters. */
  open(title: string, results: TestCaseResult[], onlyFailures: boolean): void {
    this.results = results;
    this.title.textContent = title.toUpperCase();
    this.filter = onlyFailures ? 'FAILED' : 'ALL';
    this.search.value = '';
    this.selected = 0;
    this.show();
  }

  /** Shows again with the previous filter and selection (back from details). */
  reopen(): void {
    this.show();
  }

  /** Selects a test when the list is shown next (if it is in the current filter). */
  select(testCaseId: string): void {
    this.focusId = testCaseId;
    if (this.isOpen) this.refresh();
  }

  /** Re-renders rows (triage changed) keeping filter and selection. */
  update(): void {
    if (this.isOpen) this.refresh();
  }

  private matches(r: TestCaseResult, f: Filter): boolean {
    if (f === 'ALL') return true;
    if (f === 'OPEN') return isFailure(r) && this.triageOf(r) === 'NOT_INVESTIGATED';
    return bucket(r.status) === f;
  }

  close(): void {
    this.root.hidden = true;
    this.search.blur();
  }

  private show(): void {
    this.root.hidden = false;
    this.reportBtn.hidden = !this.onReport;
    this.refresh();
    // After the current key event, so the opening "E" isn't typed into the field
    setTimeout(() => this.search.focus(), 0);
  }

  private refresh(): void {
    const count = (f: Filter) => this.results.filter((r) => this.matches(r, f)).length;
    this.chips.innerHTML = FILTERS.filter((f) => f === 'ALL' || count(f) > 0 || (f === 'OPEN' && this.filter === 'OPEN'))
      .map((f) => `<button type="button" data-filter="${f}" class="${f === this.filter ? 'active' : ''}">${f.toLowerCase()} <span class="hud-dim">${count(f)}</span></button>`)
      .join('');

    const terms = this.search.value.trim().toLowerCase().split(/\s+/).filter(Boolean);
    this.visible = this.results
      .filter((r) => this.matches(r, this.filter))
      .filter((r) => {
        const hay = `${r.name} ${r.testCaseId} ${r.group} ${r.errorMessage ?? ''} ${this.commentOf(r)}`.toLowerCase();
        return terms.every((t) => hay.includes(t));
      })
      // Failures first, then by name
      .sort((a, b) => Number(isFailure(b)) - Number(isFailure(a)) || a.name.localeCompare(b.name));
    if (this.focusId) {
      const i = this.visible.findIndex((r) => r.testCaseId === this.focusId);
      if (i >= 0) this.selected = i;
      this.focusId = undefined;
    }
    this.selected = Math.min(this.selected, Math.max(0, this.visible.length - 1));
    this.list.innerHTML = this.visible.map((r, i) => this.row(r, i)).join('') || '<div class="logv-msg hud-dim">No results match.</div>';
    this.list.querySelector('.sel')?.scrollIntoView({ block: 'nearest' });
  }

  private row(r: TestCaseResult, i: number): string {
    const dot = r.name.lastIndexOf('.');
    const cls = dot > 0 ? r.name.slice(0, dot) : '';
    const method = dot > 0 ? r.name.slice(dot + 1) : r.name;
    // All lines: frameworks like RestAssured put the useful part on line 2
    const lines = (r.errorMessage ?? '').split('\n').map((l) => l.trim()).filter(Boolean);
    // Generic headers ("1 expectation failed.") say nothing when details follow
    if (lines.length > 1 && /^\d+ expectations? failed\.?$/i.test(lines[0])) lines.shift();
    const err = lines.join(' · ');
    const tri = isFailure(r) ? this.triageOf(r) : undefined;
    const note = isFailure(r) ? this.commentOf(r).split('\n')[0] : '';
    const same = isFailure(r) ? this.sameErrorCount(r) : 0;
    const triage = tri ? `<span class="tri tri-${tri.toLowerCase()}">${TRIAGE_LABEL[tri]}</span>` : '<span></span>';
    return `
      <div class="runsel-row testlist-row ${i === this.selected ? 'sel' : ''}" data-i="${i}" role="option">
        <span class="badge st-bg-${r.status.toLowerCase()}">${r.status}</span>
        ${triage}
        <span class="runsel-job">${escapeHtml(method)}<br><span class="hud-dim">${escapeHtml(cls)} · ${escapeHtml(r.testCaseId)} · ${escapeHtml(r.group)}</span></span>
        <span class="testlist-err ${isFailure(r) ? 'st-failed' : 'hud-dim'}">${same > 1 ? `<span class="same-badge" title="${same} failures have exactly this error">×${same}</span> ` : ''}${escapeHtml(err)}${
          note ? `<br><span class="testlist-note" title="${escapeHtml(this.commentOf(r))}">✎ ${escapeHtml(note)}</span>` : ''
        }</span>
        <span class="runsel-when hud-dim">${formatDuration(r.durationMs)}</span>
      </div>`;
  }

  private move(delta: number): void {
    if (!this.visible.length) return;
    this.selected = (this.selected + delta + this.visible.length) % this.visible.length;
    const rows = this.list.querySelectorAll('.runsel-row');
    rows.forEach((row, i) => row.classList.toggle('sel', i === this.selected));
    rows[this.selected]?.scrollIntoView({ block: 'nearest' });
  }
}
