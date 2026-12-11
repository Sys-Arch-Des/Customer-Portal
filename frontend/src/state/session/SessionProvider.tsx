import { createContext, useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { setTokenProvider } from '../../shared/http/httpClient';

export interface SessionUser {
  id: string;
  role: 'CUSTOMER' | 'ADMIN';
  displayName?: string;
}

export interface SessionValue {
  user: SessionUser | null;
  accessToken: string | null;
  signIn: (user: SessionUser, accessToken: string, refreshToken: string) => void;
  signOut: () => void;
}

const REFRESH_KEY = 'cp.refreshToken';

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
    tokenRef.current = accessToken;
  }, [accessToken]);

  useEffect(() => {
    setTokenProvider(() => tokenRef.current);
  }, []);

  const signIn = useCallback((u: SessionUser, access: string, refresh: string) => {
    setUser(u);
    setAccessToken(access);
    sessionStorage.setItem(REFRESH_KEY, refresh);
  }, []);

  const signOut = useCallback(() => {
    setUser(null);
    setAccessToken(null);
    sessionStorage.removeItem(REFRESH_KEY);
  }, []);

  const value = useMemo(() => ({ user, accessToken, signIn, signOut }), [user, accessToken, signIn, signOut]);
  return <SessionContext.Provider value={value}>{children}</SessionContext.Provider>;
}
