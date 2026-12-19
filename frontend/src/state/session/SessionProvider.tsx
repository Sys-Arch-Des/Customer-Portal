import { createContext, useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { HttpError, setTokenProvider } from '../../shared/http/httpClient';
import { readAccess, restoreSession, type SessionApi, type SessionTokens, type SessionUser } from './restoreSession';
import { scheduleSessionRefresh } from './scheduleSessionRefresh';
import { sessionStore } from './sessionStore';

export interface SessionValue {
  user: SessionUser | null;
  isAuthenticated: boolean;
  sessionExpired: boolean;
  restoreStatus: 'ready' | 'restoring' | 'failed';
  retryRestore: () => void;
  beginSignIn: () => AbortController;
  signIn: (user: SessionUser, tokens: SessionTokens & { refreshToken: string }) => void;
  signOut: () => void;
}

export const SessionContext = createContext<SessionValue | null>(null);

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
export function SessionProvider({ children, refreshSession, getCurrentCustomer }: {
  children: ReactNode;
} & SessionApi) {
  const [session, setSession] = useState<{ user: SessionUser; expiresAt: number } | null>(null);
  const [sessionExpired, setSessionExpired] = useState(false);
  const [restoreStatus, setRestoreStatus] = useState<SessionValue['restoreStatus']>(
    () => sessionStore.getRefreshToken() ? 'restoring' : 'ready',
  );
  const accessRef = useRef<ReturnType<typeof readAccess> | null>(null);
  const stopRefresh = useRef<(() => void) | null>(null);
  const restoreRequest = useRef<AbortController | null>(null);
  const loginRequest = useRef<AbortController | null>(null);

  useEffect(() => {
    setTokenProvider(() => {
      const access = accessRef.current;
      return access && access.expiresAt > Date.now() ? access.token : null;
    });
    return () => {
      loginRequest.current?.abort();
      setTokenProvider(() => null);
    };
  }, []);

  // Different login forms share one active attempt for this session.
  const beginSignIn = useCallback(() => {
    loginRequest.current?.abort();
    const request = new AbortController();
    loginRequest.current = request;
    return request;
  }, []);

  const signIn = useCallback<SessionValue['signIn']>((user, tokens) => {
    const access = readAccess(tokens);
    if (!tokens.refreshToken) throw new Error('The server did not return a refresh token.');
    sessionStore.setRefreshToken(tokens.refreshToken);
    loginRequest.current = null;
    restoreRequest.current?.abort();
    setRestoreStatus('ready');
    stopRefresh.current?.();
    accessRef.current = access;
    setSession({ user, expiresAt: access.expiresAt });
    setSessionExpired(false);
  }, []);

  const signOut = useCallback(() => {
    loginRequest.current?.abort();
    loginRequest.current = null;
    restoreRequest.current?.abort();
    setRestoreStatus('ready');
    stopRefresh.current?.();
    stopRefresh.current = null;
    accessRef.current = null;
    setSession(null);
    setSessionExpired(false);
    sessionStore.clear();
  }, []);

  const retryRestore = useCallback(() => {
    const refreshToken = sessionStore.getRefreshToken();
    if (!refreshToken || accessRef.current || restoreRequest.current) return;

    const request = new AbortController();
    const { signal } = request;
    restoreRequest.current = request;
    setRestoreStatus('restoring');

    void restoreSession(refreshToken, { refreshSession, getCurrentCustomer }, signal).then((result) => {
      if (restoreRequest.current === request) restoreRequest.current = null;
      if (!result || signal.aborted) return;
      if (result === 'failed') {
        setRestoreStatus('failed');
        return;
      }
      setRestoreStatus('ready');
      setSessionExpired(result === 'expired');
      if (result !== 'expired') {
        accessRef.current = result.access;
        setSession({ user: result.user, expiresAt: result.access.expiresAt });
      }
    });
  }, [getCurrentCustomer, refreshSession]);

  useEffect(() => {
    // Wait until the initial mount settles so Strict Mode does not refresh the same token twice.
    const timer = window.setTimeout(retryRestore, 0);
    return () => {
      window.clearTimeout(timer);
      restoreRequest.current?.abort();
      restoreRequest.current = null;
    };
  }, [retryRestore]);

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
    () => ({
      user: session?.user ?? null, isAuthenticated: session !== null, sessionExpired,
      restoreStatus, retryRestore, beginSignIn, signIn, signOut,
    }),
    [session, sessionExpired, restoreStatus, retryRestore, beginSignIn, signIn, signOut],
  );
  return <SessionContext.Provider value={value}>{children}</SessionContext.Provider>;
}
