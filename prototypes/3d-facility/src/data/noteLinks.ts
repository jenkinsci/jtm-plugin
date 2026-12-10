/**
 * Links in a triage note (ticket, chat thread, build), shown as clickable chips
 * under the note. Only http(s). Same rules as NoteLinks.java and run-detail.js
 * in the plugin.
 */
export interface NoteLink {
  url: string;
  label: string;
}

const MAX_LINKS = 5;
const MAX_LABEL = 40;

export function noteLinks(text: string | null | undefined): NoteLink[] {
  const out: NoteLink[] = [];
  const seen = new Set<string>();
  const re = /https?:\/\/[^\s<>"'`]+/gi;
  let m: RegExpExecArray | null;
  while ((m = re.exec(text ?? '')) && out.length < MAX_LINKS) {
    const url = trimUrl(m[0]);
    let u: URL;
    try {
      u = new URL(url);
    } catch {
      continue;
    }
    if (!/^https?:$/.test(u.protocol) || !u.hostname || seen.has(url)) continue;
    seen.add(url);
    out.push({ url, label: linkLabel(u) });
  }
  return out;
}

/** Drops punctuation that ends the sentence and unbalanced closing brackets. */
export function trimUrl(url: string): string {
  const count = (s: string, c: string) => s.split(c).length - 1;
  let u = url;
  for (;;) {
    const before = u;
    u = u.replace(/[.,;:!?]+$/, '');
    if (u.endsWith(')') && count(u, '(') < count(u, ')')) u = u.slice(0, -1);
    if (u.endsWith(']') && count(u, '[') < count(u, ']')) u = u.slice(0, -1);
    if (u === before) return u;
  }
}

/** "PAY-123" for a ticket, "#91" for an issue / pull or merge request, else host and last segment. */
function linkLabel(u: URL): string {
  let path = u.pathname;
  try {
    path = decodeURI(path);
  } catch {
    // keep encoded
  }
  const segments = path.split('/').filter(Boolean);
  const last = segments.length ? segments[segments.length - 1] : '';
  if (/^[A-Z][A-Z0-9_]+-\d+$/.test(last)) return last;
  const key = /(?:^|&)selectedIssue=([A-Z][A-Z0-9_]+-\d+)/.exec(u.search.replace(/^\?/, ''));
  if (key) return key[1];
  const issue = /\/(?:issues|pull|pulls|merge_requests)\/(\d+)(?:\/|$)/.exec(path);
  if (issue) return '#' + issue[1];
  const host = u.hostname.replace(/^www\./, '');
  const label = segments.length ? host + (segments.length === 1 ? '/' : '/…/') + last : host;
  return label.length > MAX_LABEL ? label.slice(0, MAX_LABEL - 1) + '…' : label;
}
