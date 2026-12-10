import { describe, expect, it } from 'vitest';
import { parseLog } from './LogViewer';

describe('parseLog', () => {
  it('classifies errors, warnings and stack frames that follow an error', () => {
    const p = parseLog(
      [
        '02:03:41 INFO  request ok',
        '02:03:41 WARN  latency high',
        '02:03:42 ERROR capture failed',
        'com.example.PspGatewayTimeoutException: Read timed out',
        '\tat com.example.PspGatewayClient.capture(PspGatewayClient.java:142)',
        'Caused by: java.net.SocketTimeoutException: Read timed out',
        '02:03:43 INFO  back to normal',
        '\tat not.a.frame.after.Info(Foo.java:1)',
        'HTTP/1.1 503 Service Unavailable',
      ].join('\n'),
    );
    expect(p.levels).toEqual(['', 'warn', 'err', 'err', 'err', 'err', '', '', 'err']);
  });

  it('keeps only the last lines of very long logs and reports the offset', () => {
    const text = Array.from({ length: 12 }, (_, i) => `line ${i + 1}`).join('\n') + '\n';
    const p = parseLog(text, 5);
    expect(p.lines).toEqual(['line 8', 'line 9', 'line 10', 'line 11', 'line 12']);
    expect(p.offset).toBe(7);
  });

  it('normalises Windows line endings', () => {
    expect(parseLog('a\r\nb\r\n').lines).toEqual(['a', 'b']);
  });
});
