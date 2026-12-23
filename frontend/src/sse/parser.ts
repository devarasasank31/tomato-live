/**
 * Incremental Server-Sent Events parser (WHATWG "event stream" algorithm,
 * the subset the backend emits).
 *
 * Pure and framework-free so chunk boundaries, multi-line data and comment
 * heartbeats can be tested directly: the parser is fed arbitrary byte-string
 * chunks and emits complete events only on blank-line dispatch.
 */

export interface SseEvent {
  event: string;
  data: string;
}

export function parseSse(
  chunk: string,
  buffer: { text: string },
  onEvent: (event: SseEvent) => void,
): void {
  // Normalise the combined buffer (not just the chunk) so a CRLF split across
  // two chunks still collapses before the frame boundary is searched.
  buffer.text = (buffer.text + chunk).replace(/\r\n/g, '\n');
  let boundary: number;
  while ((boundary = buffer.text.indexOf('\n\n')) !== -1) {
    const rawEvent = buffer.text.slice(0, boundary);
    buffer.text = buffer.text.slice(boundary + 2);
    dispatch(rawEvent, onEvent);
  }
}

function dispatch(rawEvent: string, onEvent: (event: SseEvent) => void): void {
  let event = 'message';
  const dataLines: string[] = [];
  for (const line of rawEvent.split('\n')) {
    if (line.startsWith(':')) {
      continue; // comment / heartbeat frame
    }
    const colon = line.indexOf(':');
    const field = colon === -1 ? line : line.slice(0, colon);
    let value = colon === -1 ? '' : line.slice(colon + 1);
    if (value.startsWith(' ')) {
      value = value.slice(1);
    }
    if (field === 'event') {
      event = value;
    } else if (field === 'data') {
      dataLines.push(value);
    }
    // `id:` and `retry:` are ignored — the backend does not use them.
  }
  if (dataLines.length > 0) {
    onEvent({ event, data: dataLines.join('\n') });
  }
}
