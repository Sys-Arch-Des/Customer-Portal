import { HttpError } from '../../shared/http/httpClient';
import { sessionStore } from './sessionStore';

export interface SessionUser {
  id: string;
  role: 'CUSTOMER' | 'ADMIN';
  displayName?: string;
}

export interface SessionTokens {
  accessToken: string;
  accessTokenExpiresAt: string;
  refreshToken?: string;
}

export interface SessionApi {
  refreshSession: (refreshToken: string, signal: AbortSignal) => Promise<SessionTokens>;
  getCurrentCustomer: (accessToken: string, signal: AbortSignal) => Promise<SessionUser>;
}

export function readAccess(tokens: SessionTokens) {
  const expiresAt = Date.parse(tokens.accessTokenExpiresAt);
  if (!tokens.accessToken || !Number.isFinite(expiresAt) || expiresAt <= Date.now()) {
    throw new Error('The server did not return a valid access token and expiry.');
  }
  return { token: tokens.accessToken, expiresAt };
}

export async function restoreSession(refreshToken: string, api: SessionApi, signal: AbortSignal) {
  let refreshing = true;
  try {
    const tokens = await api.refreshSession(refreshToken, signal);
    if (signal.aborted) return null;
    refreshing = false;
    // Refresh can rotate the credential before the profile request completes.
    if (tokens.refreshToken) sessionStore.setRefreshToken(tokens.refreshToken);
    const access = readAccess(tokens);
    const user = await api.getCurrentCustomer(access.token, signal);
    if (signal.aborted) return null;
    return { user, access };
  } catch (error) {
    if (signal.aborted) return null;
    if (refreshing && error instanceof HttpError && error.status === 401) {
      sessionStore.clear();
      return 'expired';
    }
    return 'failed';
  }
}
