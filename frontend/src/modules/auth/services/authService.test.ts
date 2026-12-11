import { afterEach, describe, expect, it, vi } from 'vitest';
import { setTokenProvider } from '../../../shared/http/httpClient';
import { authService } from './authService';

describe('authService transport integration', () => {
  afterEach(() => {
    setTokenProvider(() => null);
    vi.unstubAllGlobals();
  });

  it('sends registration fields through shared HTTP without attaching an access token', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(new Response(JSON.stringify({ message: 'Activation code sent.' }), {
      status: 200,
      headers: { 'Content-Type': 'application/json' },
    }));
    vi.stubGlobal('fetch', fetchMock);
    setTokenProvider(() => 'memory-only-jwe');

    await authService.register({
      displayName: 'Ada Lovelace', email: 'ada@example.com', phone: '+84901234567', password: 'StrongPass8', countryCode: 'VN',
    });

    const [url, init] = fetchMock.mock.calls[0];
    expect(String(url)).toBe('/api/v1/auth/register');
    expect(init?.method).toBe('POST');
    expect(init?.headers).not.toHaveProperty('Authorization');
    expect(JSON.parse(String(init?.body))).toEqual({
      displayName: 'Ada Lovelace', email: 'ada@example.com', phone: '+84901234567', password: 'StrongPass8', countryCode: 'VN',
    });
    expect(String(url)).not.toMatch(/password|token|secret/i);
  });

  it('refreshes with the rotating token in the body and keeps it out of the URL', async () => {
    const nextSession = {
      user: { id: 'user-1', role: 'CUSTOMER' }, accessToken: 'next-jwe', refreshToken: 'next-refresh',
    };
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(new Response(JSON.stringify(nextSession), {
      status: 200,
      headers: { 'Content-Type': 'application/json' },
    }));
    vi.stubGlobal('fetch', fetchMock);
    setTokenProvider(() => 'old-jwe');

    await expect(authService.refresh('old-refresh')).resolves.toEqual(nextSession);

    const [url, init] = fetchMock.mock.calls[0];
    expect(String(url)).toBe('/api/v1/auth/refresh');
    expect(init?.headers).not.toHaveProperty('Authorization');
    expect(JSON.parse(String(init?.body))).toEqual({ refreshToken: 'old-refresh' });
    expect(String(url)).not.toContain('old-refresh');
  });
});
