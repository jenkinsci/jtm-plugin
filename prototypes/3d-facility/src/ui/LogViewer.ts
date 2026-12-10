import { el, escapeHtml, q } from './Hud';

export interface LogTab {
  label: string;
  caption?: string;
  /** Inline content … */
  text?: string;
  /** … or a file loaded on first view. */
  url?: string;
}

export type LoadText = (url: string) => Promise<string>;

const MAX_LINES = 5000;
const ERROR_RE = /\b(ERROR|FATAL|SEVERE|FAIL(ED)?)\b|\[error\]|Exception|^\s*Caused by:|HTTP\/\d(\.\d)? [45]\d\d/i;
const WARN_RE = /\bWARN(ING)?\b|\[warning\]/i;

type Level = 'err' | 'warn' | '';

export interface Parsed {
  lines: string[];
  levels: Level[];
  /** Index offset when the log was truncated to the last MAX_LINES lines. */
  offset: number;
}

/**
 * Log viewer: tabs per log, error/warning highlighting, text filter,
 * "errors only", jump to first error, link to the raw file.
 * Opens scrolled to the first error, because that is usually why you look.
 */
export class LogViewer {
  readonly root: HTMLElement;
  private readonly tabsEl: HTMLElement;
  private readonly body: HTMLElement;
  private readonly info: HTMLElement;
  private readonly filter: HTMLInputElement;
  private readonly errorsOnly: HTMLInputElement;
  private readonly raw: HTMLAnchorElement;
  private tabs: LogTab[] = [];
  private active = 0;
  private readonly cache = new Map<LogTab, Promise<Parsed>>();
  private renderToken = 0;

  constructor(private readonly loadText: LoadText) {
    this.root = el('div', 'logv');
    this.root.innerHTML = `
      <div class="logv-tabs" role="tablist"></div>
      <div class="logv-bar">
        <input type="search" class="logv-filter" placeholder="Filter lines…" spellcheck="false" />
        <label><input type="checkbox" class="logv-errors" /> errors &amp; warnings only</label>
        <button type="button" class="logv-first">↧ first error</button>
        <span class="logv-info hud-dim"></span>
        <a class="logv-raw" target="_blank" rel="noopener">open raw ↗</a>
      </div>
      <div class="logv-body" tabindex="0"></div>`;
    this.tabsEl = q(this.root, '.logv-tabs');
    this.body = q(this.root, '.logv-body');
    this.info = q(this.root, '.logv-info');
    this.filter = q<HTMLInputElement>(this.root, '.logv-filter');
    this.errorsOnly = q<HTMLInputElement>(this.root, '.logv-errors');
    this.raw = q<HTMLAnchorElement>(this.root, '.logv-raw');

    this.tabsEl.addEventListener('click', (e) => {
      const b = (e.target as HTMLElement).closest<HTMLElement>('[data-tab]');
      if (b) this.select(Number(b.dataset.tab));
    });
    let t = 0;
    this.filter.addEventListener('input', () => {
      clearTimeout(t);
      t = window.setTimeout(() => void this.render(false), 120);
    });
    this.errorsOnly.addEventListener('change', () => void this.render(false));
    q(this.root, '.logv-first').addEventListener('click', () => this.scrollToFirstError());
  }

  show(tabs: LogTab[]): void {
    this.tabs = tabs;
    this.cache.clear();
    this.filter.value = '';
    this.errorsOnly.checked = false;
    this.tabsEl.innerHTML = tabs
      .map(
        (t, i) =>
          `<button type="button" role="tab" data-tab="${i}" title="${escapeHtml(t.caption ?? t.label)}">${escapeHtml(t.label)}</button>`,
      )
      .join('');
    this.select(0);
  }

  private select(i: number): void {
    this.active = i;
    this.tabsEl.querySelectorAll<HTMLElement>('[data-tab]').forEach((b) => {
      b.classList.toggle('active', Number(b.dataset.tab) === i);
    });
    const tab = this.tabs[i];
    this.raw.hidden = !tab?.url;
    if (tab?.url) this.raw.href = tab.url;
    void this.render(true);
  }

  private parsed(tab: LogTab): Promise<Parsed> {
    let p = this.cache.get(tab);
    if (!p) {
      p = (tab.url ? this.loadText(tab.url) : Promise.resolve(tab.text ?? '')).then((t) => parseLog(t));
      this.cache.set(tab, p);
    }
    return p;
  }

  private async render(jumpToError: boolean): Promise<void> {
    const tab = this.tabs[this.active];
    if (!tab) return;
    const token = ++this.renderToken;
    this.body.innerHTML = '<div class="logv-msg hud-dim">Loading…</div>';
    let data: Parsed;
    try {
      data = await this.parsed(tab);
    } catch (err) {
      if (token === this.renderToken) {
        this.body.innerHTML = `<div class="logv-msg">Could not load log: ${escapeHtml(String(err))}</div>`;
      }
      return;
    }
    if (token !== this.renderToken) return; // a newer render started meanwhile

    const needle = this.filter.value.trim().toLowerCase();
    const onlyErr = this.errorsOnly.checked;
    const html: string[] = [];
    let shown = 0;
    let errors = 0;
    data.lines.forEach((line, i) => {
      const lvl = data.levels[i];
      if (lvl === 'err') errors++;
      if (onlyErr && !lvl) return;
      if (needle && !line.toLowerCase().includes(needle)) return;
      shown++;
      html.push(
        `<div class="ln ${lvl}" data-i="${i}"><span class="no">${i + 1 + data.offset}</span><span class="tx">${
          needle ? highlight(line, needle) : escapeHtml(line) || ' '
        }</span></div>`,
      );
    });
    this.body.innerHTML = html.join('') || '<div class="logv-msg hud-dim">No matching lines.</div>';
    const truncated = data.offset ? ` · showing last ${MAX_LINES} lines` : '';
    this.info.textContent = `${shown}/${data.lines.length} lines · ${errors} error line${errors === 1 ? '' : 's'}${truncated}`;
    if (jumpToError) this.scrollToFirstError();
    else this.body.scrollTop = 0;
  }

  private scrollToFirstError(): void {
    const first = this.body.querySelector<HTMLElement>('.ln.err');
    if (!first) return;
    this.body.querySelectorAll('.ln.focus').forEach((e) => e.classList.remove('focus'));
    first.classList.add('focus');
    this.body.scrollTop = first.offsetTop - this.body.clientHeight / 3;
  }
}

export function parseLog(text: string, maxLines = MAX_LINES): Parsed {
  let lines = text.replace(/\r\n?/g, '\n').replace(/\n$/, '').split('\n');
  let offset = 0;
  if (lines.length > maxLines) {
    offset = lines.length - maxLines;
    lines = lines.slice(offset);
  }
  // Stack frames ("\tat …") belong to the error above them.
  const levels: Level[] = [];
  lines.forEach((l, i) => {
    if (ERROR_RE.test(l)) levels.push('err');
    else if (/^\s+at\s/.test(l) && levels[i - 1] === 'err') levels.push('err');
    else if (WARN_RE.test(l)) levels.push('warn');
    else levels.push('');
  });
  return { lines, levels, offset };
}

function highlight(line: string, needle: string): string {
  const lower = line.toLowerCase();
  let out = '';
  let from = 0;
  for (let i = lower.indexOf(needle); i >= 0; i = lower.indexOf(needle, from)) {
    out += escapeHtml(line.slice(from, i)) + '<mark>' + escapeHtml(line.slice(i, i + needle.length)) + '</mark>';
    from = i + needle.length;
  }
  return out + escapeHtml(line.slice(from));
}
