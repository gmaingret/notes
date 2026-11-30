/* eslint-disable react-refresh/only-export-components */
import { createContext, useContext, useEffect, useState, type ReactNode, useCallback } from 'react';
import { toast } from 'sonner';
import { apiClient } from '../api/client';

type User = { id: string; email: string };

type AuthContextValue = {
  accessToken: string | null;
  user: User | null;
  isLoading: boolean;
  login: (email: string, password: string) => Promise<void>;
  register: (email: string, password: string) => Promise<void>;
  logout: () => Promise<void>;
};

const AuthContext = createContext<AuthContextValue | null>(null);

/** Set once this browser has had a valid session; allows opening the app offline. */
const OFFLINE_OK_KEY = 'notes-offline-ok';
/** Placeholder used while offline. The server rejects it, which triggers a normal refresh. */
export const OFFLINE_TOKEN = 'offline';

export function AuthProvider({ children }: { children: ReactNode }) {
  const [accessToken, setAccessToken] = useState<string | null>(null);
  const [user, setUser] = useState<User | null>(null);
  const [isLoading, setIsLoading] = useState(true); // loading until silent refresh completes

  const applyToken = useCallback((token: string, userData: User) => {
    setAccessToken(token);
    try { localStorage.setItem(OFFLINE_OK_KEY, '1'); } catch { /* storage unavailable */ }
    setUser(userData);
    apiClient.setToken(token);
  }, []);

  const clearAuth = useCallback(() => {
    setAccessToken(null);
    setUser(null);
    apiClient.setToken(null);
  }, []);

  // Silent refresh on mount — restore session from httpOnly refresh cookie
  useEffect(() => {
    fetch('/api/auth/refresh', { method: 'POST', credentials: 'include' })
      .then(r => r.ok ? r.json() : null)
      .then(data => {
        if (data?.accessToken) {
          setAccessToken(data.accessToken);
          apiClient.setToken(data.accessToken);
          try { localStorage.setItem(OFFLINE_OK_KEY, '1'); } catch { /* storage unavailable */ }
        }
      })
      .catch(() => {
        // Network error (not a 401): if this browser was signed in before, open the
        // app in offline mode — the service worker serves the last-seen data. The
        // placeholder token is rejected once back online, and the 401 interceptor
        // then refreshes the session normally.
        let wasSignedIn = false;
        try { wasSignedIn = localStorage.getItem(OFFLINE_OK_KEY) === '1'; } catch { /* storage unavailable */ }
        if (wasSignedIn) {
          setAccessToken(OFFLINE_TOKEN);
          apiClient.setToken(OFFLINE_TOKEN);
        }
      })
      .finally(() => setIsLoading(false));
  }, []);

  // Handle Google OAuth token in URL hash fragment (after OAuth redirect)
  useEffect(() => {
    const hash = window.location.hash;
    const match = hash.match(/[#&]?token=([^&]+)/);
    if (match) {
      const token = decodeURIComponent(match[1]);
      setAccessToken(token); // eslint-disable-line react-hooks/set-state-in-effect
      apiClient.setToken(token);
      // Clean fragment from URL without triggering navigation
      window.history.replaceState(null, '', window.location.pathname);
      setIsLoading(false);
    }
  }, []);

  // Refresh handler for 401 interceptor: calls POST /api/auth/refresh and returns new token or null
  const refreshAccessToken = useCallback(async (): Promise<string | null> => {
      const res = await fetch('/api/auth/refresh', {
        method: 'POST',
        credentials: 'include',
      });
      // Only a refused refresh token ends the session (null → logout). A 5xx or a
      // network error (e.g. the server restarting during a deploy) throws instead:
      // the request fails but the user stays signed in and the next call retries.
      if (res.status === 401 || res.status === 403) return null;
      if (!res.ok) throw new Error(`Session refresh failed (HTTP ${res.status})`);
      const data = await res.json();
      if (data?.accessToken) {
        // Update React state — handleUnauthorized in client.ts will call setToken()
        setAccessToken(data.accessToken);
        return data.accessToken;
      }
      return null;
  }, []);

  // Logout handler for 401 interceptor: shows toast and clears auth state
  const handleSessionExpired = useCallback(() => {
    toast.error('Session expired — please log in again');
    clearAuth();
  }, [clearAuth]);

  // Inject refresh and logout handlers into apiClient on mount
  useEffect(() => {
    apiClient.setRefreshHandler(refreshAccessToken);
    apiClient.setLogoutHandler(handleSessionExpired);
    return () => {
      apiClient.setRefreshHandler(null);
      apiClient.setLogoutHandler(null);
    };
  }, [refreshAccessToken, handleSessionExpired]);

  const login = useCallback(async (email: string, password: string) => {
    const data = await apiClient.post<{ accessToken: string; user: User }>(
      '/api/auth/login',
      { email, password }
    );
    applyToken(data.accessToken, data.user);
  }, [applyToken]);

  const register = useCallback(async (email: string, password: string) => {
    const data = await apiClient.post<{ accessToken: string; user: User }>(
      '/api/auth/register',
      { email, password }
    );
    applyToken(data.accessToken, data.user);
  }, [applyToken]);

  const logout = useCallback(async () => {
    await apiClient.post('/api/auth/logout').catch(() => {});
    // Offline copies belong to this account only.
    try { localStorage.removeItem(OFFLINE_OK_KEY); } catch { /* storage unavailable */ }
    navigator.serviceWorker?.controller?.postMessage('clear-api-cache');
    clearAuth();
  }, [clearAuth]);

  return (
    <AuthContext.Provider value={{ accessToken, user, isLoading, login, register, logout }}>
      {children}
    </AuthContext.Provider>
  );
}

export function useAuth(): AuthContextValue {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error('useAuth must be used within AuthProvider');
  return ctx;
}
