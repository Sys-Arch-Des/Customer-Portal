import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { setTokenProvider } from '../../../shared/http/httpClient';
import { readActivationLink } from '../hooks/activationLink';
import { authService, needsGoogleRegistration } from './authService';

const fetchMock = vi.fn<typeof fetch>();

function jsonResponse(data: unknown, status = 200) {
  return new Response(JSON.stringify(data), { status, headers: { 'Content-Type': 'application/json' } });
}

describe('auth service through shared HTTP', () => {
  beforeEach(() => {
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    setTokenProvider(() => null);
  });

  it('unwraps registration success and preserves backend validation errors', async () => {
    const input = {
      email: 'guest@example.test', phone: '+84912345678',
      countryOfResidence: 'VN', birthday: '2000-06-15', password: 'example only',
    };
    const registered = {
      customerId: 'c-test', email: input.email, accountStatus: 'PENDING_ACTIVATION', activationEmailSent: true,
    };
    fetchMock.mockResolvedValueOnce(jsonResponse({ data: registered }, 201));
    await expect(authService.register(input)).resolves.toEqual(registered);
    expect(fetchMock).toHaveBeenLastCalledWith('/api/v1/auth/register', expect.objectContaining({
      method: 'POST', body: JSON.stringify(input),
    }));

    const fieldErrors = [{ field: 'email', message: 'Enter a valid email address.' }];
    fetchMock.mockResolvedValueOnce(jsonResponse({
      error: { code: 'VALIDATION_ERROR', message: 'Invalid registration', retryable: false, fieldErrors },
    }, 422));
    await expect(authService.register(input)).rejects.toMatchObject({ status: 422, error: { fieldErrors } });
  });

  it('reads the code from the Identity email URL and sends it only in the activation body', async () => {
    const link = new URL('https://roomscanner.example.test/activate?token=example-code');
    const code = readActivationLink(link.search, link.hash);
    expect(code).toBe('example-code');
    if (code === null) throw new Error('The activation link is missing its code.');
    fetchMock.mockResolvedValueOnce(jsonResponse({
      error: { code: 'ACTIVATION_TOKEN_ALREADY_USED', message: 'Already used', retryable: false },
    }, 409));
    await expect(authService.activate(code)).rejects.toMatchObject({
      error: { code: 'ACTIVATION_TOKEN_ALREADY_USED' },
    });
    expect(fetchMock).toHaveBeenCalledWith('/api/v1/auth/activate', expect.objectContaining({
      method: 'POST', body: JSON.stringify({ activationToken: 'example-code' }),
    }));
  });

  it('continues accepting previously issued activation links and ignores the scrubbed URL', () => {
    expect(readActivationLink('', '#activationToken=legacy-code')).toBe('legacy-code');
    expect(readActivationLink('?activationToken=legacy-code', '')).toBe('legacy-code');
    expect(readActivationLink('', '')).toBeNull();
  });

  it('returns login expiry and refresh expiry metadata without inferring token lifetimes', async () => {
    const credentials = { identifier: '+84912345678', password: 'example only' };
    const tokens = {
      customer: { customerId: 'c-test', role: 'CUSTOMER', email: 'guest@example.test' },
      accessToken: 'fixture-access',
      accessTokenExpiresAt: '2027-01-10T12:15:00Z',
      refreshToken: 'fixture-refresh',
      refreshTokenExpiresAt: '2027-01-17T12:00:00Z',
      tokenType: 'Bearer',
    };
    fetchMock.mockResolvedValueOnce(jsonResponse({ data: tokens }));
    const login = new AbortController();
    await expect(authService.login(credentials, login.signal)).resolves.toEqual(tokens);
    expect(fetchMock).toHaveBeenCalledWith('/api/v1/auth/login', expect.objectContaining({
      method: 'POST', body: JSON.stringify(credentials), signal: login.signal,
    }));

    const renewed = { accessToken: 'fixture-next', accessTokenExpiresAt: '2027-01-10T12:30:00Z' };
    fetchMock.mockResolvedValueOnce(jsonResponse({ data: renewed }));
    const { signal } = new AbortController();
    await expect(authService.refresh(tokens.refreshToken, signal)).resolves.toEqual(renewed);
    expect(fetchMock).toHaveBeenLastCalledWith('/api/v1/auth/refresh', expect.objectContaining({
      method: 'POST', body: JSON.stringify({ refreshToken: tokens.refreshToken }), signal,
    }));
  });

  it('uses only the new access credential to load the customer profile after refresh', async () => {
    const profile = { customerId: 'c-test', email: 'guest@example.test' };
    fetchMock.mockResolvedValueOnce(jsonResponse({ data: profile }));
    const { signal } = new AbortController();
    await expect(authService.getCurrentCustomer('fixture-next', signal)).resolves.toEqual({
      id: profile.customerId, role: 'CUSTOMER',
    });
    expect(fetchMock).toHaveBeenLastCalledWith('/api/v1/customers/me', expect.objectContaining({
      method: 'GET', headers: expect.objectContaining({ Authorization: 'Bearer fixture-next' }), signal,
    }));
  });

  it('sends the access credential in the logout header and handles an empty success response', async () => {
    setTokenProvider(() => 'fixture-access');
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
    await expect(authService.logout('fixture-refresh')).resolves.toBeUndefined();
    expect(fetchMock).toHaveBeenCalledWith('/api/v1/auth/logout', expect.objectContaining({
      headers: expect.objectContaining({ Authorization: 'Bearer fixture-access' }),
      body: JSON.stringify({ refreshToken: 'fixture-refresh' }),
    }));
  });

  it('exchanges a Google code and tells a sign-in apart from a registration request (HTTP-04)', async () => {
    const signal = new AbortController().signal;
    const required = {
      status: 'REGISTRATION_REQUIRED', registrationToken: 'reg-token', registrationTokenExpiresAt: '2026-12-17T10:10:00Z',
      email: 'guest@gmail.test', displayName: 'Guest', requiredFields: ['phone', 'countryOfResidence', 'birthday'],
    };
    fetchMock.mockResolvedValueOnce(jsonResponse({ data: required }, 202));
    const first = await authService.googleExchange('code-1', 'http://localhost:5173/auth/google/callback', signal);
    expect(needsGoogleRegistration(first)).toBe(true);
    expect(fetchMock).toHaveBeenLastCalledWith('/api/v1/auth/google/exchange', expect.objectContaining({
      method: 'POST',
      body: JSON.stringify({ authorizationCode: 'code-1', redirectUri: 'http://localhost:5173/auth/google/callback' }),
    }));

    const signedIn = {
      customer: { customerId: 'c-1', email: 'guest@gmail.test', role: 'CUSTOMER' },
      accessToken: 'jwe', accessTokenExpiresAt: '2026-12-17T10:15:00Z',
      refreshToken: '1.s.r', refreshTokenExpiresAt: '2026-12-24T10:00:00Z', tokenType: 'Bearer',
    };
    fetchMock.mockResolvedValueOnce(jsonResponse({ data: signedIn }, 201));
    const profile = { phone: '+84912345678', countryOfResidence: 'VN', birthday: '2000-06-15' };
    const registered = await authService.googleRegister('reg-token', profile, signal);
    expect(needsGoogleRegistration(registered)).toBe(false);
    expect(fetchMock).toHaveBeenLastCalledWith('/api/v1/auth/google/register', expect.objectContaining({
      method: 'POST', body: JSON.stringify({ registrationToken: 'reg-token', ...profile }),
    }));
  });
});
