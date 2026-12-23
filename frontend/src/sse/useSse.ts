import { useCallback, useEffect, useRef, useState } from 'react';
import { parseSse, type SseEvent } from './parser';

export type StreamState = 'connecting' | 'open' | 'error';

/**
 * The server sends a comment heartbeat every 15 s. If nothing at all arrives
 * for longer than this, the pipe is dead even though the socket still looks
 * open — proxies can hold a client response after the upstream connection is
 * gone (half-open connections after a network drop behave the same way).
 */
const SILENCE_TIMEOUT_MS = 35_000;
const SILENCE_CHECK_MS = 5_000;

/**
 * Opens a GET stream against `url` and invokes `onEvent` for every frame.
 *
 * Uses fetch + ReadableStream instead of EventSource because the endpoint
 * requires an Authorization header. On failure the state becomes `error`;
 * calling {@link retry} re-opens the connection — no silent infinite
 * reconnect loop, the UI shows what happened.
 */
export function useSse(
  url: string,
  onEvent: (event: SseEvent) => void,
  enabled = true,
): { state: StreamState; error: string | null; retry: () => void } {
  const [state, setState] = useState<StreamState>('connecting');
  const [error, setError] = useState<string | null>(null);
  const [attempt, setAttempt] = useState(0);
  const handlerRef = useRef(onEvent);
  handlerRef.current = onEvent;

  useEffect(() => {
    if (!enabled) {
      return;
    }
    const controller = new AbortController();
    let cancelled = false;
    let lastActivity = Date.now();
    let silenceTimer: ReturnType<typeof setInterval> | undefined;
    setState('connecting');
    setError(null);

    (async () => {
      try {
        const { getToken } = await import('../api/session');
        const token = getToken();
        const response = await fetch(url, {
          headers: {
            Accept: 'text/event-stream',
            ...(token ? { Authorization: `Bearer ${token}` } : {}),
          },
          signal: controller.signal,
        });
        if (!response.ok || !response.body) {
          throw new Error(`Stream rejected with status ${response.status}`);
        }
        if (cancelled) {
          return;
        }
        setState('open');
        // Every byte from the server (heartbeat or event) proves the pipe is
        // alive; the watchdog below compares against the last one seen.
        silenceTimer = setInterval(() => {
          if (Date.now() - lastActivity > SILENCE_TIMEOUT_MS) {
            setState('error');
            setError('Stream went quiet — no heartbeat from the server');
            controller.abort();
          }
        }, SILENCE_CHECK_MS);
        const reader = response.body.getReader();
        const decoder = new TextDecoder();
        const buffer = { text: '' };
        for (;;) {
          const { done, value } = await reader.read();
          if (done) {
            break;
          }
          lastActivity = Date.now();
          parseSse(decoder.decode(value, { stream: true }), buffer, (event) =>
            handlerRef.current(event),
          );
        }
        if (!cancelled) {
          // Server closed the stream (or the emitter timed out): surface it
          // rather than pretending the connection is still live.
          setState('error');
          setError('Stream closed by the server');
        }
      } catch (streamError) {
        if (cancelled || controller.signal.aborted) {
          // Unmounted, retried, or the silence watchdog already reported it.
          return;
        }
        setState('error');
        setError(
          streamError instanceof Error ? streamError.message : 'Stream failed',
        );
      }
    })();

    return () => {
      cancelled = true;
      controller.abort();
      if (silenceTimer !== undefined) {
        clearInterval(silenceTimer);
      }
    };
  }, [url, enabled, attempt]);

  const retry = useCallback(() => setAttempt((n) => n + 1), []);
  return { state, error, retry };
}
