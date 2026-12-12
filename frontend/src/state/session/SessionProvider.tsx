import { createContext, useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { HttpError, setTokenProvider } from '../../shared/http/httpClient';
import { scheduleSessionRefresh } from './scheduleSessionRefresh';
import { sessionStore } from './sessionStore';

export interface SessionUser {
  id: string;
  role: 'CUSTOMER' | 'ADMIN';
  displayName?: string;
}

export interface SessionValue {
  user: SessionUser | null;
  isAuthenticated: boolean;
  sessionExpired: boolean;
  signIn: (user: SessionUser, tokens: SessionTokens & { refreshToken: string }) => void;
  signOut: () => void;
}

export const SessionContext = createContext<SessionValue | null>(null);

interface SessionTokens {
  accessToken: string;
  accessTokenExpiresAt: string;
  refreshToken?: string;
}

function readAccess(tokens: SessionTokens) {
  const expiresAt = Date.parse(tokens.accessTokenExpiresAt);
  if (!tokens.accessToken || !Number.isFinite(expiresAt) || expiresAt <= Date.now()) {
    throw new Error('The server did not return a valid access token and expiry.');
  }
  return { token: tokens.accessToken, expiresAt };
}

function canRetryRefresh(error: unknown) {
  if (error instanceof HttpError) {
    return error.status === 429 || error.status >= 500;
  }
  return error instanceof TypeError;
}

/**
 * Global session state (FE-L05). The access JWE stays in memory only; the refresh token is kept in
 * sessionStorage and cleared on logout. Never put either in URLs or logs.
 */
export function SessionProvider({ children, refreshSession }: {
  children: ReactNode;
  refreshSession: (refreshToken: string, signal: AbortSignal) => Promise<SessionTokens>;
}) {
  const [session, setSession] = useState<{ user: SessionUser; expiresAt: number } | null>(null);
  const [sessionExpired, setSessionExpired] = useState(false);
  const accessRef = useRef<ReturnType<typeof readAccess> | null>(null);
  const stopRefresh = useRef<(() => void) | null>(null);

  useEffect(() => {
    setTokenProvider(() => {
      const access = accessRef.current;
      return access && access.expiresAt > Date.now() ? access.token : null;
    });
    return () => setTokenProvider(() => null);
  }, []);

  const signIn = useCallback<SessionValue['signIn']>((user, tokens) => {
    const access = readAccess(tokens);
    if (!tokens.refreshToken) throw new Error('The server did not return a refresh token.');
    sessionStore.setRefreshToken(tokens.refreshToken);
    stopRefresh.current?.();
    accessRef.current = access;
    setSession({ user, expiresAt: access.expiresAt });
    setSessionExpired(false);
  }, []);

  const signOut = useCallback(() => {
    stopRefresh.current?.();
    stopRefresh.current = null;
    accessRef.current = null;
    setSession(null);
    setSessionExpired(false);
    sessionStore.clear();
  }, []);

  useEffect(() => {
    if (!session) return;
    const stop = scheduleSessionRefresh({
      expiresAt: session.expiresAt,
      refresh: (signal) => {
        const token = sessionStore.getRefreshToken();
        if (!token) return Promise.reject(new Error('The refresh token is missing.'));
        return refreshSession(token, signal);
      },
      onRefreshed: (tokens) => {
        const access = readAccess(tokens);
        if (tokens.refreshToken) sessionStore.setRefreshToken(tokens.refreshToken);
        accessRef.current = access;
        setSession({ user: session.user, expiresAt: access.expiresAt });
      },
      onSessionEnded: () => {
        signOut();
        setSessionExpired(true);
      },
      canRetry: canRetryRefresh,
    });
    stopRefresh.current = stop;
    return () => {
      stop();
      if (stopRefresh.current === stop) stopRefresh.current = null;
    };
  }, [refreshSession, session, signOut]);

  const value = useMemo(
    () => ({ user: session?.user ?? null, isAuthenticated: session !== null, sessionExpired, signIn, signOut }),
    [session, sessionExpired, signIn, signOut],
  );
  return <SessionContext.Provider value={value}>{children}</SessionContext.Provider>;
}
