import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError, apiFetch } from './client';

const TOKEN_KEY = 'tomato.token';

function mockFetch(response: {
  status?: number;
  body?: unknown;
  raw?: string;
}) {
  const mock = vi.fn().mockResolvedValue({
    ok: (response.status ?? 200) < 400,
    status: response.status ?? 200,
    text: async () =>
      response.raw ?? (response.body === undefined ? '' : JSON.stringify(response.body)),
  });
  vi.stubGlobal('fetch', mock);
  return mock;
}

afterEach(() => {
  vi.unstubAllGlobals();
  localStorage.removeItem(TOKEN_KEY);
  localStorage.removeItem('tomato.user');
});

describe('apiFetch', () => {
  it('returns the parsed body on success', async () => {
    mockFetch({ body: [{ id: 'o-1' }] });
    const result = await apiFetch<{ id: string }[]>('/api/orders');
    expect(result).toEqual([{ id: 'o-1' }]);
  });

  it('sends a relative URL with JSON content type and the stored bearer token', async () => {
    localStorage.setItem(TOKEN_KEY, 'tok-123');
    const mock = mockFetch({ body: {} });
    await apiFetch('/api/support/messages', { method: 'POST', body: '{"message":"hi"}' });
    const [url, init] = mock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/support/messages');
    expect(new Headers(init.headers).get('Authorization')).toBe('Bearer tok-123');
    expect(new Headers(init.headers).get('Content-Type')).toBe('application/json');
  });

  it('decodes the backend error envelope into ApiError', async () => {
    mockFetch({
      status: 409,
      body: {
        timestamp: 'now',
        status: 409,
        error: 'Conflict',
        code: 'illegal_transition',
        message: 'Cannot move DELIVERED back to READY',
      },
    });
    await expect(apiFetch('/api/orders/x/status')).rejects.toMatchObject({
      name: 'ApiError',
      status: 409,
      code: 'illegal_transition',
      message: 'Cannot move DELIVERED back to READY',
    });
  });

  it('turns a network failure into a 0/network_error ApiError', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockRejectedValue(new TypeError('Failed to fetch')),
    );
    await expect(apiFetch('/api/orders')).rejects.toMatchObject({
      status: 0,
      code: 'network_error',
    });
  });

  it('fires the unauthorized event on 401 so the session can be dropped', async () => {
    const listener = vi.fn();
    window.addEventListener('tomato:unauthorized', listener);
    mockFetch({ status: 401, body: { code: 'unauthorized', message: 'expired' } });
    await expect(apiFetch('/api/orders')).rejects.toBeInstanceOf(ApiError);
    expect(listener).toHaveBeenCalledTimes(1);
    window.removeEventListener('tomato:unauthorized', listener);
  });

  it('falls back to a generic message when the body is not JSON', async () => {
    mockFetch({ status: 500, raw: '<html>gateway exploded</html>' });
    await expect(apiFetch('/api/orders')).rejects.toMatchObject({
      status: 500,
      code: 'http_500',
      message: 'Request failed with status 500',
    });
  });
});
