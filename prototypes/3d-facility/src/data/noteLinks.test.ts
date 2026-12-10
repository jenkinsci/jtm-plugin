import { describe, expect, it } from 'vitest';
import { noteLinks } from './noteLinks';

/** Same cases as NoteLinksTest.java in the plugin. */
const show = (t: string | null) => noteLinks(t).map((l) => `${l.label} ${l.url}`);

describe('noteLinks', () => {
  it('labels tickets, issues and pages', () => {
    expect(show('PSP down, see https://jira.example.com/browse/PAY-123.')).toEqual([
      'PAY-123 https://jira.example.com/browse/PAY-123',
    ]);
    expect(show('(https://github.com/acme/shop/issues/91) and https://gitlab.example.com/g/p/-/merge_requests/7/diffs')).toEqual([
      '#91 https://github.com/acme/shop/issues/91',
      '#7 https://gitlab.example.com/g/p/-/merge_requests/7/diffs',
    ]);
    expect(show('https://wiki.example.com/x/Payment_(gateway)')).toEqual([
      'wiki.example.com/…/Payment_(gateway) https://wiki.example.com/x/Payment_(gateway)',
    ]);
    expect(show('https://jira.example.com/secure/RapidBoard.jspa?rapidView=1&selectedIssue=PAY-9')).toEqual([
      'PAY-9 https://jira.example.com/secure/RapidBoard.jspa?rapidView=1&selectedIssue=PAY-9',
    ]);
    expect(show('https://www.example.com/')).toEqual(['example.com https://www.example.com/']);
    expect(show('https://example.com/runbook')).toEqual(['example.com/runbook https://example.com/runbook']);
  });

  it('only http links, no duplicates, at most five', () => {
    expect(show('javascript:alert(1) data:text/html,x ftp://x/y file:///etc/passwd')).toEqual([]);
    expect(show('https://a.example/PAY-1 again https://a.example/PAY-1')).toHaveLength(1);
    expect(show([1, 2, 3, 4, 5, 6].map((i) => `https://a.example/${i}`).join(' '))).toHaveLength(5);
    expect(show(null)).toEqual([]);
    expect(show('no link here')).toEqual([]);
    expect(show('https://x.example/a"onmouseover=alert(1)')).toEqual(['x.example/a https://x.example/a']);
    expect(show('<https://x.example/b>')).toEqual(['x.example/b https://x.example/b']);
    expect(show('https://x.example/q?a=1|2')).toEqual(['x.example/q https://x.example/q?a=1|2']);
  });
});
