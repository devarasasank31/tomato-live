import { describe, expect, it } from 'vitest';
import { parseSse, type SseEvent } from './parser';

function collect() {
  const events: SseEvent[] = [];
  const buffer = { text: '' };
  const feed = (chunk: string) => parseSse(chunk, buffer, (e) => events.push(e));
  return { events, feed };
}

describe('parseSse', () => {
  it('dispatches a single named event with a JSON payload', () => {
    const { events, feed } = collect();
    feed('event: snapshot\ndata: {"id":"abc"}\n\n');
    expect(events).toEqual([{ event: 'snapshot', data: '{"id":"abc"}' }]);
  });

  it('buffers events split across arbitrary chunk boundaries', () => {
    const { events, feed } = collect();
    feed('event: statu');
    feed('s\ndata: {"status":"ACCE');
    feed('PTED"}\n');
    expect(events).toHaveLength(0); // not dispatched yet
    feed('\n');
    expect(events).toEqual([{ event: 'status', data: '{"status":"ACCEPTED"}' }]);
  });

  it('dispatches several events carried in one chunk', () => {
    const { events, feed } = collect();
    feed('event: a\ndata: 1\n\nevent: b\ndata: 2\n\n');
    expect(events).toEqual([
      { event: 'a', data: '1' },
      { event: 'b', data: '2' },
    ]);
  });

  it('ignores heartbeat comments without emitting anything', () => {
    const { events, feed } = collect();
    feed(': hb\n');
    feed(': hb\n');
    expect(events).toHaveLength(0);
  });

  it('joins multi-line data with newlines per the spec', () => {
    const { events, feed } = collect();
    feed('event: status\ndata: line1\ndata: line2\n\n');
    expect(events[0].data).toBe('line1\nline2');
  });

  it('defaults to the message event name when no event field is present', () => {
    const { events, feed } = collect();
    feed('data: plain\n\n');
    expect(events).toEqual([{ event: 'message', data: 'plain' }]);
  });

  it('tolerates CRLF line endings from any intermediary', () => {
    const { events, feed } = collect();
    feed('event: status\r\ndata: {"status":"READY"}\r\n\r\n');
    expect(events).toEqual([{ event: 'status', data: '{"status":"READY"}' }]);
  });

  it('keeps a trailing partial frame buffered instead of emitting it', () => {
    const { events, feed } = collect();
    feed('event: rider\ndata: {"lat":12.9');
    expect(events).toHaveLength(0);
    feed('"}\n\n');
    expect(events).toEqual([{ event: 'rider', data: '{"lat":12.9"}' }]);
  });
});
