import { createContext, useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { setTokenProvider } from '../../shared/http/httpClient';
import { sessionStore } from './sessionStore';

export interface SessionUser {
  id: string;
  role: 'CUSTOMER' | 'ADMIN';
  displayName?: string;
}

export interface SessionValue {
  user: SessionUser | null;
  isAuthenticated: boolean;
  signIn: (user: SessionUser, accessToken: string, refreshToken: string) => void;
  signOut: () => void;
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

  useEffect(() => {
    setTokenProvider(() => tokenRef.current);
    return () => setTokenProvider(() => null);
  }, []);

  const signIn = useCallback((u: SessionUser, access: string, refresh: string) => {
    sessionStore.setRefreshToken(refresh);
    tokenRef.current = access;
    setUser(u);
    setAccessToken(access);
  }, []);

  const signOut = useCallback(() => {
    tokenRef.current = null;
    setUser(null);
    setAccessToken(null);
    sessionStore.clear();
  }, []);

  const value = useMemo(
    () => ({ user, isAuthenticated: Boolean(user && accessToken), signIn, signOut }),
    [user, accessToken, signIn, signOut],
  );
  return <SessionContext.Provider value={value}>{children}</SessionContext.Provider>;
}
