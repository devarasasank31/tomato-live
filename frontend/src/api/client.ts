import { getToken, notifyUnauthorized } from './session';

/** Error carrying the backend's structured envelope (code + message). */
export class ApiError extends Error {
  readonly status: number;
  readonly code: string;

  constructor(status: number, code: string, message: string) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
  }
}

const BASE: string = (import.meta.env.VITE_API_BASE as string | undefined) ?? '';

interface ErrorEnvelope {
  status?: number;
  code?: string;
  message?: string;
}

/**
 * Fetch wrapper: same-origin relative URLs, bearer token attached, backend
 * error envelope decoded into {@link ApiError}. A 401 clears the session and
 * notifies the auth layer instead of leaving a dead token in place.
 */
export async function apiFetch<T>(
  path: string,
  init: RequestInit = {},
): Promise<T> {
  const headers = new Headers(init.headers);
  if (init.body && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }
  const token = getToken();
  if (token) {
    headers.set('Authorization', `Bearer ${token}`);
  }

  let response: Response;
  try {
    response = await fetch(BASE + path, { ...init, headers });
  } catch (networkError) {
    throw new ApiError(
      0,
      'network_error',
      networkError instanceof Error ? networkError.message : 'Network request failed',
    );
  }

  if (response.status === 204) {
    return undefined as T;
  }

  const text = await response.text();
  let body: unknown = null;
  if (text.length > 0) {
    try {
      body = JSON.parse(text);
    } catch {
      body = null;
    }
  }

  if (!response.ok) {
    const envelope = (body ?? {}) as ErrorEnvelope;
    if (response.status === 401) {
      notifyUnauthorized();
    }
    throw new ApiError(
      response.status,
      envelope.code ?? `http_${response.status}`,
      envelope.message ?? `Request failed with status ${response.status}`,
    );
  }

  return body as T;
}

export function postJson<T>(path: string, payload: unknown): Promise<T> {
  return apiFetch<T>(path, { method: 'POST', body: JSON.stringify(payload) });
}
