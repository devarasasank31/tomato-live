import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useState,
  type ReactNode,
} from 'react';
import { postJson } from '../api/client';
import {
  clearSession,
  getStoredUser,
  getToken,
  storeSession,
  UNAUTHORIZED_EVENT,
  type StoredUser,
} from '../api/session';
import type { AuthResponse } from '../api/types';

interface AuthState {
  token: string | null;
  user: StoredUser | null;
  login: (email: string, password: string) => Promise<void>;
  logout: () => void;
}

const AuthContext = createContext<AuthState | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [token, setToken] = useState<string | null>(() => getToken());
  const [user, setUser] = useState<StoredUser | null>(() => getStoredUser());

  const logout = useCallback(() => {
    clearSession();
    setToken(null);
    setUser(null);
  }, []);

  const login = useCallback(async (email: string, password: string) => {
    const response = await postJson<AuthResponse>('/api/auth/login', {
      email,
      password,
    });
    const stored: StoredUser = {
      userId: response.userId,
      role: response.role,
      displayName: response.displayName,
    };
    storeSession(response.accessToken, stored);
    setToken(response.accessToken);
    setUser(stored);
  }, []);

  // Any 401 from the API drops the session instead of retrying with a dead token.
  useEffect(() => {
    window.addEventListener(UNAUTHORIZED_EVENT, logout);
    return () => window.removeEventListener(UNAUTHORIZED_EVENT, logout);
  }, [logout]);

  const value = useMemo(
    () => ({ token, user, login, logout }),
    [token, user, login, logout],
  );
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthState {
  const context = useContext(AuthContext);
  if (!context) {
    throw new Error('useAuth must be used inside AuthProvider');
  }
  return context;
}
