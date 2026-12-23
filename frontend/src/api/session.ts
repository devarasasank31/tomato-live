/**
 * Token storage shared by the auth context and the API client.
 *
 * One module owns the localStorage key so login, logout and the 401 interceptor
 * can never disagree about where the session lives.
 */

const TOKEN_KEY = 'tomato.token';
const USER_KEY = 'tomato.user';

export interface StoredUser {
  userId: string;
  role: string;
  displayName: string;
}

export function getToken(): string | null {
  try {
    return localStorage.getItem(TOKEN_KEY);
  } catch {
    return null;
  }
}

export function getStoredUser(): StoredUser | null {
  try {
    const raw = localStorage.getItem(USER_KEY);
    return raw ? (JSON.parse(raw) as StoredUser) : null;
  } catch {
    return null;
  }
}

export function storeSession(token: string, user: StoredUser): void {
  try {
    localStorage.setItem(TOKEN_KEY, token);
    localStorage.setItem(USER_KEY, JSON.stringify(user));
  } catch {
    // Private-mode browsers: the session simply lasts until reload.
  }
}

export function clearSession(): void {
  try {
    localStorage.removeItem(TOKEN_KEY);
    localStorage.removeItem(USER_KEY);
  } catch {
    // Nothing to clear.
  }
}

/** Fired by the API client on 401 so the app can drop back to the login screen. */
export const UNAUTHORIZED_EVENT = 'tomato:unauthorized';

export function notifyUnauthorized(): void {
  window.dispatchEvent(new Event(UNAUTHORIZED_EVENT));
}
