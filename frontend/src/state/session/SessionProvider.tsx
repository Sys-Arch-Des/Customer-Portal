import { createContext, useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { authService, type AuthSession } from '../../modules/auth/services/authService';
import { setTokenProvider } from '../../shared/http/httpClient';
import { sessionStore } from './sessionStore';

export const ACCESS_TOKEN_LIFETIME_MS = 15 * 60 * 1000;
export const REFRESH_SAFETY_MARGIN_MS = 60 * 1000;
export const SILENT_REFRESH_DELAY_MS = ACCESS_TOKEN_LIFETIME_MS - REFRESH_SAFETY_MARGIN_MS;

export interface SessionUser {
  id: string;
  role: 'CUSTOMER' | 'ADMIN';
  displayName?: string;
}

export interface SessionValue {
  user: SessionUser | null;
  isAuthenticated: boolean;
  signIn: (user: SessionUser, accessToken: string, refreshToken: string) => void;
  signOut: () => Promise<void>;
}

export const SessionContext = createContext<SessionValue | null>(null);

/**
 * Global session state (FE-L05). The access JWE stays in memory only; the refresh token is kept in
 * sessionStorage and cleared on logout. Never put either in URLs or logs.
 */
export function SessionProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<SessionUser | null>(null);
  const [accessToken, setAccessToken] = useState<string | null>(null);
  const tokenRef = useRef<string | null>(null);
  const refreshTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const acceptSessionRef = useRef<(session: AuthSession) => void>(() => undefined);

  const clearLocalSession = useCallback(() => {
    if (refreshTimer.current) clearTimeout(refreshTimer.current);
    refreshTimer.current = null;
    tokenRef.current = null;
    setUser(null);
    setAccessToken(null);
    sessionStore.clear();
  }, []);

  const acceptSession = useCallback((session: AuthSession) => {
    if (refreshTimer.current) clearTimeout(refreshTimer.current);
    sessionStore.setRefreshToken(session.refreshToken);
    tokenRef.current = session.accessToken;
    setUser(session.user);
    setAccessToken(session.accessToken);
    refreshTimer.current = setTimeout(() => {
      void authService.refresh(session.refreshToken)
        .then((nextSession) => acceptSessionRef.current(nextSession))
        .catch(clearLocalSession);
    }, SILENT_REFRESH_DELAY_MS);
  }, [clearLocalSession]);
  acceptSessionRef.current = acceptSession;

  const signIn = useCallback((u: SessionUser, access: string, refresh: string) => {
    acceptSession({ user: u, accessToken: access, refreshToken: refresh });
  }, [acceptSession]);

  const signOut = useCallback(async () => {
    const refreshToken = sessionStore.getRefreshToken();
    try {
      if (refreshToken) await authService.logout(refreshToken);
    } finally {
      clearLocalSession();
    }
  }, [clearLocalSession]);

  useEffect(() => {
    let active = true;
    setTokenProvider(() => tokenRef.current);
    const refreshToken = sessionStore.getRefreshToken();
    if (refreshToken) {
      void authService.refresh(refreshToken)
        .then((session) => { if (active) acceptSession(session); })
        .catch(() => { if (active) clearLocalSession(); });
    }
    return () => {
      active = false;
      if (refreshTimer.current) clearTimeout(refreshTimer.current);
      setTokenProvider(() => null);
    };
  }, [acceptSession, clearLocalSession]);

  const value = useMemo(
    () => ({ user, isAuthenticated: Boolean(user && accessToken), signIn, signOut }),
    [user, accessToken, signIn, signOut],
  );
  return <SessionContext.Provider value={value}>{children}</SessionContext.Provider>;
}
