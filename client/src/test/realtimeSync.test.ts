import { describe, it, expect } from 'vitest';
import { createSseParser } from '../hooks/useRealtimeSync';

describe('createSseParser', () => {
  it('parses complete events and skips keepalive comments', () => {
    const parse = createSseParser();
    const msgs = parse('retry: 5000\n\n: keepalive\n\nevent: changed\ndata: {"origin":"a"}\n\n');
    expect(msgs).toEqual([{ event: 'changed', data: '{"origin":"a"}' }]);
  });

  it('buffers a message split across chunks', () => {
    const parse = createSseParser();
    expect(parse('event: chan')).toEqual([]);
    expect(parse('ged\ndata: {"or')).toEqual([]);
    expect(parse('igin":null}\n\n')).toEqual([{ event: 'changed', data: '{"origin":null}' }]);
  });

  it('handles CRLF line endings and several events in one chunk', () => {
    const parse = createSseParser();
    const msgs = parse('event: changed\r\ndata: 1\r\n\r\nevent: changed\r\ndata: 2\r\n\r\n');
    expect(msgs.map(m => m.data)).toEqual(['1', '2']);
  });
});
