import { act, renderHook } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { useSse } from './useSse';

const encoder = new TextEncoder();

/**
 * A fetch response whose body behaves like a live SSE pipe: pushed chunks are
 * delivered to the pending reader, `end()` closes it, and with nothing pushed
 * the read stays pending forever — the shape of a half-open connection whose
 * upstream already died.
 */
function fakeStream() {
  const queue: Uint8Array[] = [];
  const waiters: Array<
    (result: { done: boolean; value?: Uint8Array }) => void
  > = [];
  let ended = false;

  const body = {
    getReader: () => ({
      read: (): Promise<{ done: boolean; value?: Uint8Array }> => {
        if (queue.length > 0) {
          return Promise.resolve({ done: false, value: queue.shift()! });
        }
        if (ended) {
          return Promise.resolve({ done: true });
        }
        return new Promise((resolve) => waiters.push(resolve));
      },
    }),
  };

  return {
    response: { ok: true, status: 200, body },
    push(text: string) {
      const bytes = encoder.encode(text);
      const waiter = waiters.shift();
      if (waiter) {
        waiter({ done: false, value: bytes });
      } else {
        queue.push(bytes);
      }
    },
    end() {
      ended = true;
      const waiter = waiters.shift();
      if (waiter) {
        waiter({ done: true });
      }
    },
  };
}

/** Lets the effect's dynamic import and the fetch promise settle. */
async function flush() {
  // A real macrotask (setTimeout is deliberately not faked): the effect's
  // dynamic import of the session module may need more than microtask ticks
  // on its first, cold load.
  for (let i = 0; i < 50; i++) {
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 0));
    });
  }
}

async function openStream(stream: ReturnType<typeof fakeStream>) {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue(stream.response),
  );
  const view = renderHook(() => useSse('/api/orders/abc/track', () => {}));
  await flush();
  expect(view.result.current.state).toBe('open');
  stream.push(': hb\n\n'); // the server's 15 s comment heartbeat
  await flush();
  return view;
}

afterEach(() => {
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

describe('useSse silence watchdog', () => {
  it('reports an error when the stream goes quiet past the heartbeat window', async () => {
    vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] });
    const stream = fakeStream();
    const { result, unmount } = await openStream(stream);

    expect(result.current.state).toBe('open');
    // No heartbeat for well over 35 s: the socket may still look open, but the
    // pipe is dead (e.g. a proxy holding the response after the upstream died).
    await act(async () => {
      vi.advanceTimersByTime(45_000);
    });
    expect(result.current.state).toBe('error');
    expect(result.current.error).toMatch(/quiet/i);
    unmount();
  });

  it('stays open while heartbeats keep arriving, then errors after silence', async () => {
    vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] });
    const stream = fakeStream();
    const { result, unmount } = await openStream(stream);

    await act(async () => {
      vi.advanceTimersByTime(30_000);
    });
    expect(result.current.state).toBe('open');

    // A heartbeat at t=30 s resets the watchdog.
    await act(async () => {
      stream.push(': hb\n\n');
      await Promise.resolve();
      await Promise.resolve();
    });
    await act(async () => {
      vi.advanceTimersByTime(30_000);
    });
    expect(result.current.state).toBe('open');

    // Nothing after t=30 s: past the window by t=70 s.
    await act(async () => {
      vi.advanceTimersByTime(10_000);
    });
    expect(result.current.state).toBe('error');
    unmount();
  });

  it('surfaces a server-side close as an error', async () => {
    const stream = fakeStream();
    const { result, unmount } = await openStream(stream);

    await act(async () => {
      stream.end();
      await Promise.resolve();
    });
    expect(result.current.state).toBe('error');
    expect(result.current.error).toMatch(/closed by the server/i);
    unmount();
  });

  it('retry re-opens the connection after the watchdog gave up', async () => {
    vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] });
    const first = fakeStream();
    const second = fakeStream();
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(first.response)
      .mockResolvedValueOnce(second.response);
    vi.stubGlobal('fetch', fetchMock);
    const { result, unmount } = renderHook(() =>
      useSse('/api/orders/abc/track', () => {}),
    );
    await flush();
    first.push(': hb\n\n');
    await flush();
    expect(result.current.state).toBe('open');

    await act(async () => {
      vi.advanceTimersByTime(45_000);
    });
    expect(result.current.state).toBe('error');

    await act(async () => {
      result.current.retry();
    });
    await flush();
    second.push(': hb\n\n');
    await flush();
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(result.current.state).toBe('open');
    unmount();
  });
});
