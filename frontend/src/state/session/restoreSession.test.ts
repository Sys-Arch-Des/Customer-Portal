import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { HttpError } from '../../shared/http/httpClient';
import { restoreSession, type SessionApi } from './restoreSession';
import { sessionStore } from './sessionStore';

const user = { id: 'customer-test', role: 'CUSTOMER' } as const;
const tokens = {
  accessToken: 'fixture-access',
  accessTokenExpiresAt: new Date(Date.now() + 15 * 60_000).toISOString(),
  refreshToken: 'fixture-rotated',
};

function sessionApi() {
  return {
    refreshSession: vi.fn<SessionApi['refreshSession']>().mockResolvedValue(tokens),
    getCurrentCustomer: vi.fn<SessionApi['getCurrentCustomer']>().mockResolvedValue(user),
  };
}

describe('session restoration after reload', () => {
  beforeEach(() => {
    const storage = new Map<string, string>();
    vi.stubGlobal('window', {
      sessionStorage: {
        getItem: (key: string) => storage.get(key) ?? null,
        setItem: (key: string, value: string) => storage.set(key, value),
        removeItem: (key: string) => storage.delete(key),
      },
    });
    sessionStore.setRefreshToken('fixture-saved');
  });

  afterEach(() => vi.unstubAllGlobals());

  it('renews access with the stored refresh token and reloads the customer', async () => {
    const api = sessionApi();
    const { signal } = new AbortController();
    await expect(restoreSession('fixture-saved', api, signal)).resolves.toMatchObject({
      user, access: { token: 'fixture-access' },
    });
    expect(api.refreshSession).toHaveBeenCalledWith('fixture-saved', signal);
    expect(api.getCurrentCustomer).toHaveBeenCalledWith('fixture-access', signal);
    expect(sessionStore.getRefreshToken()).toBe('fixture-rotated');
  });

  it('clears a revoked refresh token without attempting to load a customer', async () => {
    const api = sessionApi();
    api.refreshSession.mockRejectedValue(new HttpError(401, {
      code: 'REFRESH_TOKEN_INVALID', message: 'Expired token', retryable: false,
    }));
    await expect(restoreSession('fixture-saved', api, new AbortController().signal)).resolves.toBe('expired');
    expect(api.getCurrentCustomer).not.toHaveBeenCalled();
    expect(sessionStore.getRefreshToken()).toBeNull();
  });

  it('retains the rotated refresh token if the profile request fails and can be retried', async () => {
    const api = sessionApi();
    api.getCurrentCustomer.mockRejectedValue(new TypeError('Network unavailable'));
    await expect(restoreSession('fixture-saved', api, new AbortController().signal)).resolves.toBe('failed');
    expect(sessionStore.getRefreshToken()).toBe('fixture-rotated');
  });

  it('ignores a refresh that completes after the session is replaced', async () => {
    const api = sessionApi();
    const request = new AbortController();
    const restoration = restoreSession('fixture-saved', api, request.signal);
    request.abort();
    sessionStore.setRefreshToken('fixture-new-login');
    await expect(restoration).resolves.toBeNull();
    expect(api.getCurrentCustomer).not.toHaveBeenCalled();
    expect(sessionStore.getRefreshToken()).toBe('fixture-new-login');
  });
});
