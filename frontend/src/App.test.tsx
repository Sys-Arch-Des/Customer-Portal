// @vitest-environment happy-dom
import { act, StrictMode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { App } from './App';
import { sessionStore } from './state/session/sessionStore';

const request = vi.fn<typeof fetch>();
let root: Root;

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.stubGlobal('fetch', request.mockReset());
  root = createRoot(document.body.appendChild(document.createElement('div')));
});

afterEach(() => {
  act(() => root.unmount());
  document.body.replaceChildren();
  sessionStore.clear();
  vi.useRealTimers();
  vi.unstubAllEnvs();
  vi.unstubAllGlobals();
});

async function open(path: string) {
  window.history.replaceState(null, '', path);
  await act(async () => root.render(<App />));
}

it('keeps the three stay destinations separate from guest account links', async () => {
  await open('/');
  const links = (label: string) => Array.from(document.querySelectorAll(`nav[aria-label="${label}"] a`),
    link => link.getAttribute('href'));
  expect(links('Main')).toEqual(['/search', '/bookings', '/reviews/me']);
  expect(links('Account')).toEqual(['/login', '/register']);
});

it('restores the session before the first My Reviews request on a direct reload', async () => {
  vi.useFakeTimers();
  sessionStore.setRefreshToken('fixture-refresh');
  request
    .mockResolvedValueOnce(Response.json({ data: {
      accessToken: 'fixture-restored', accessTokenExpiresAt: new Date(Date.now() + 900_000).toISOString(),
    } }))
    .mockResolvedValueOnce(Response.json({ data: { customerId: 'c-test' } }))
    .mockResolvedValueOnce(Response.json({ data: { items: [], nextCursor: null } }));

  await open('/reviews/me');
  expect(document.body.textContent).toContain('Restoring your session');
  expect(request).not.toHaveBeenCalled();
  await act(async () => { await vi.advanceTimersByTimeAsync(0); });
  expect(request.mock.calls.map(([url]) => url)).toEqual([
        '/api/v1/auth/refresh', '/api/v1/customers/me', '/api/v1/reviews/me', '/api/v1/memberships/me',
        '/api/v1/notifications?limit=20',
  ]);
  expect(request.mock.calls[2][1]?.headers).toMatchObject({ Authorization: 'Bearer fixture-restored' });
  expect(document.querySelector('[role="alert"]')).toBeNull();
});

it('does not load protected reviews after a rejected refresh', async () => {
  vi.useFakeTimers();
  sessionStore.setRefreshToken('fixture-revoked');
  request.mockResolvedValueOnce(Response.json({
    error: { code: 'REFRESH_TOKEN_INVALID', message: 'Expired', retryable: false },
  }, { status: 401 }));
  await open('/reviews/me');
  await act(async () => { await vi.advanceTimersByTimeAsync(0); });
  expect(request.mock.calls.map(([url]) => url)).toEqual(['/api/v1/auth/refresh']);
  expect(document.body.textContent).toContain('Sign in to continue');
  expect(sessionStore.getRefreshToken()).toBeNull();
});

const details = { email: 'guest@example.test', phone: '+84 912 345 678', birthday: '2000-06-15' };
const input = (name: string) => document.querySelector<HTMLInputElement>('#' + name)!;

function loginResponse(id: string) {
  return Response.json({ data: {
    customer: { customerId: id, role: 'CUSTOMER' },
    accessToken: 'access-' + id,
    accessTokenExpiresAt: new Date(Date.now() + 900_000).toISOString(),
    refreshToken: 'refresh-' + id,
  } });
}

async function followLink(path: string) {
  await act(async () => document.querySelector<HTMLAnchorElement>(`a[href="${path}"]`)!.click());
}

async function signInAs(id: string) {
  input('identifier').value = id + '@example.test';
  input('password').value = 'Example1!';
  await act(async () => document.querySelector('form')!.requestSubmit());
}

it.each(['a newer login', 'logout'])('ignores a late login response after %s', async (event) => {
  // Ignore abort in the mock so even a response already in flight must be discarded.
  let release!: (response: Response) => void;
  request.mockReturnValueOnce(new Promise<Response>((resolve) => { release = resolve; }))
    .mockResolvedValueOnce(loginResponse('second'))
    .mockResolvedValueOnce(Response.json({ data: { items: [], nextCursor: null } }))
    .mockResolvedValueOnce(new Response(null, { status: 204 }));
  await open('/login');
  await signInAs('first');
  const signal = request.mock.calls[0][1]?.signal;
  expect(signal?.aborted).toBe(false);
  await followLink('/register');
  expect(signal?.aborted).toBe(true);
  await followLink('/login');
  await signInAs('second');
  expect(sessionStore.getRefreshToken()).toBe('refresh-second');
  if (event === 'logout') {
    await followLink('/logout');
    await act(async () => document.querySelector('form')!.requestSubmit());
    expect(sessionStore.getRefreshToken()).toBeNull();
  }

  await act(async () => release(loginResponse('first')));
  expect(sessionStore.getRefreshToken()).toBe(event === 'logout' ? null : 'refresh-second');
  expect(window.location.pathname).toBe(event === 'logout' ? '/login' : '/');
});

it.each(['', 'mailto:help@example.test'])('handles a non-pending account with support set to "%s"', async (url) => {
  vi.stubEnv('VITE_ACTIVATION_SUPPORT_URL', url);
  request.mockResolvedValueOnce(Response.json({ error: {
    code: 'ACCOUNT_NOT_PENDING_ACTIVATION', message: 'Account status changed', retryable: false,
  } }, { status: 409 }));
  await open('/activate?token=fixture-code');
  await act(async () => document.querySelector('form')!.requestSubmit());
  expect(request).toHaveBeenCalledTimes(1);
  expect(document.querySelector('h1')?.textContent).toBe('This account can no longer be activated');
  expect(document.querySelector('form')).toBeNull();
  expect(document.body.textContent).not.toContain('Enter a different code');
  expect(document.querySelector('main a[href="/login"]')).not.toBeNull();
  const support = document.querySelector('main a[href^="mailto:"]');
  expect(support?.getAttribute('href') ?? '').toBe(url);
  if (!url) expect(document.body.textContent).not.toContain('Contact RoomScanner support');
});

async function submitRegistration(password = 'Example1!', phone = details.phone) {
  await open('/register');
  for (const [name, value] of Object.entries({ ...details, phone })) input(name).value = value;
  input('password').value = input('repeatPassword').value = password;
  input('passportNumber').value = 'A123';
  const country = document.querySelector('select')!;
  country.value = 'VN';
  act(() => { country.dispatchEvent(new Event('change', { bubbles: true })); });
  await act(async () => document.querySelector('form')!.requestSubmit());
}

it('shows password and phone limits on the fields before sending HTTP-01', async () => {
  await submitRegistration('Aa1!' + 'é'.repeat(35), '+84' + '9'.repeat(13));
  expect(request).not.toHaveBeenCalled();
  expect(document.querySelector('#password-error')?.textContent).toContain('72 UTF-8 bytes');
  expect(document.querySelector('#phone-error')?.textContent).toContain('12 digits');
});

it.each(['email', 'phone'])('retains registration details and focuses the duplicate %s after editing', async (field) => {
  request.mockResolvedValueOnce(Response.json({
    error: { code: field.toUpperCase() + '_ALREADY_IN_USE', message: 'Duplicate', retryable: false },
  }, { status: 409 }));
  await submitRegistration();
  const edit = document.querySelector<HTMLButtonElement>('[role="alert"] button')!;
  expect(edit.textContent).toBe('Edit registration');
  act(() => edit.click());
  for (const [name, value] of Object.entries(details)) expect(input(name).value).toBe(value);
  expect(document.querySelector('select')!.value).toBe('VN');
  expect(document.activeElement).toBe(input(field));
  for (const name of ['password', 'repeatPassword', 'passportNumber']) expect(input(name).value).toBe('');
});

async function submitLogin(identifier = 'guest@example.test') {
  input('identifier').value = identifier;
  input('password').value = 'Example1!';
  await act(async () => document.querySelector('form')!.requestSubmit());
}

const lockoutPolicy = '5 failed attempts within 1 minute lock sign-in for 15 minutes.';
const backToSignIn = () => [...document.querySelectorAll('button')].find((b) => b.textContent === 'Back to sign in')!;

it('shows the fixed lockout policy, without a remaining-attempt count, after wrong credentials', async () => {
  request.mockResolvedValueOnce(Response.json({
    error: { code: 'INVALID_CREDENTIALS', message: 'Invalid email, phone or password.', retryable: false },
  }, { status: 401 }));
  await open('/login');
  await submitLogin();
  const alert = document.querySelector('[role="alert"]')!;
  expect(alert.textContent).toContain('Check your email or phone number and password');
  expect(alert.textContent).toContain(lockoutPolicy);
  expect(alert.textContent).not.toMatch(/remaining|attempts? left/i);
});

it('counts down a 423 lock from lockedUntil and keeps sign-in disabled until it ends', async () => {
  vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] });
  vi.setSystemTime(new Date('2026-12-13T10:00:00Z'));
  request.mockResolvedValueOnce(Response.json({
    error: { code: 'ACCOUNT_LOCKED', message: 'Too many failed sign-in attempts.', retryable: true,
      lockedUntil: '2026-12-13T10:15:00Z' },
  }, { status: 423 }));
  await open('/login');
  await submitLogin();

  expect(document.querySelector('h1')?.textContent).toBe('Sign-in is locked');
  expect(document.body.textContent).toContain(lockoutPolicy);
  expect(document.querySelector('form')).toBeNull();
  expect(document.querySelector('.rs-auth__countdown')?.textContent).toBe('15:00 left');
  expect(backToSignIn().disabled).toBe(true);
  expect(document.querySelector('header')?.textContent).not.toContain('Sign in');

  await act(async () => { vi.advanceTimersByTime(61_000); });
  expect(document.querySelector('.rs-auth__countdown')?.textContent).toBe('13:59 left');
  expect(backToSignIn().disabled).toBe(true);

  await act(async () => { vi.advanceTimersByTime(14 * 60_000); });
  expect(document.querySelector('.rs-auth__countdown')).toBeNull();
  expect(document.body.textContent).toContain('You can sign in again');
  expect(document.querySelector('h1')?.textContent).toBe('Sign-in is available again');
  expect(backToSignIn().disabled).toBe(false);
  await act(async () => backToSignIn().click());
  expect(document.querySelector('form')).not.toBeNull();
  expect(request).toHaveBeenCalledTimes(1);
});

it.each([
  { source: 'HTTP-date Retry-After', retry: 'Sun, 13 Dec 2026 10:15:00 GMT', lockedUntil: undefined, skew: 20 },
  { source: 'lockedUntil alone', retry: undefined, lockedUntil: '2026-12-13T10:15:00Z', skew: -10 },
  { source: 'delay seconds alone', retry: '900', lockedUntil: undefined, skew: -10 },
])('uses the response Date for a 423 with $source on a skewed device', async ({ retry, lockedUntil, skew }) => {
  vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] });
  vi.setSystemTime(Date.parse('2026-12-13T10:00:00Z') + skew * 60_000);
  const headers = new Headers({ Date: 'Sun, 13 Dec 2026 10:00:00 GMT' });
  if (retry) headers.set('Retry-After', retry);
  request.mockResolvedValueOnce(Response.json({
    error: { code: 'ACCOUNT_LOCKED', message: 'Locked', retryable: true, lockedUntil },
  }, { status: 423, headers }));
  await open('/login');
  await submitLogin();

  const label = new Date('2026-12-13T10:15:00Z').toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
  expect(document.querySelector('.rs-auth__countdown')?.textContent).toBe('15:00 left');
  expect(document.body.textContent).toContain(`Try again at ${label}`);
  await act(async () => { vi.advanceTimersByTime(899_000); });
  expect(backToSignIn().disabled).toBe(true);
  await act(async () => { vi.advanceTimersByTime(1_000); });
  expect(backToSignIn().disabled).toBe(false);
});

it('shows the lock without a countdown when the server gives no usable retry time', async () => {
  request.mockResolvedValueOnce(Response.json({
    error: { code: 'ACCOUNT_LOCKED', message: 'Locked', retryable: true },
  }, { status: 423 }));
  await open('/login');
  await submitLogin();
  expect(document.querySelector('h1')?.textContent).toBe('Sign-in is locked');
  expect(document.querySelector('.rs-auth__countdown')).toBeNull();
  expect(document.body.textContent).not.toContain('Try again at');
  expect(backToSignIn().disabled).toBe(false);
});

it('uses Retry-After seconds when a 423 has no lockedUntil and an invalid Date', async () => {
  vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] });
  vi.setSystemTime(new Date('2026-12-13T10:00:00Z'));
  request.mockResolvedValueOnce(Response.json({
    error: { code: 'ACCOUNT_LOCKED', message: 'Locked', retryable: true },
  }, { status: 423, headers: { Date: 'invalid', 'Retry-After': '120' } }));
  await open('/login');
  await submitLogin('+84 912 345 678');
  expect(document.querySelector('.rs-auth__countdown')?.textContent).toBe('2:00 left');
  expect(backToSignIn().disabled).toBe(true);
});

it.each([['behind', -10], ['ahead', 20]])('counts down from Retry-After when the device clock is %s', async (_, skewMinutes) => {
  vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] });
  // The server locks until 10:15 UTC; the device clock is off by skewMinutes.
  vi.setSystemTime(new Date(Date.parse('2026-12-13T10:00:00Z') + skewMinutes * 60_000));
  request.mockResolvedValueOnce(Response.json({
    error: { code: 'ACCOUNT_LOCKED', message: 'Locked', retryable: true, lockedUntil: '2026-12-13T10:15:00Z' },
  }, { status: 423, headers: { 'Retry-After': '900' } }));
  await open('/login');
  await submitLogin();
  expect(document.querySelector('.rs-auth__countdown')?.textContent).toBe('15:00 left');
  expect(backToSignIn().disabled).toBe(true);
  await act(async () => { vi.advanceTimersByTime(15 * 60_000); });
  expect(backToSignIn().disabled).toBe(false);
});

async function openGoogleCallback() {
  sessionStorage.setItem('rs.googleSignIn.state', 'state-1');
  window.history.replaceState(null, '', '/auth/google/callback?code=code-1&state=state-1');
  await act(async () => root.render(<StrictMode><App /></StrictMode>));
  await act(async () => { await vi.advanceTimersByTimeAsync(0); });
}

function googleExchanges() {
  return request.mock.calls.filter(([url]) => url === '/api/v1/auth/google/exchange');
}

it('exchanges the Google code once under StrictMode and asks a new identity for its details (202)', async () => {
  vi.useFakeTimers();
  request.mockResolvedValueOnce(Response.json({ data: {
    status: 'REGISTRATION_REQUIRED', registrationToken: 'reg-1', registrationTokenExpiresAt: '2030-01-01T00:00:00Z',
    email: 'guest@gmail.test', displayName: 'Guest', requiredFields: ['phone', 'countryOfResidence', 'birthday'],
  } }, { status: 202 }));

  await openGoogleCallback();

  expect(googleExchanges()).toHaveLength(1);
  expect(googleExchanges()[0][1]?.signal?.aborted).toBe(false);
  expect(window.location.search).toBe('');
  expect(document.body.textContent).toContain('Complete your details');
  expect(document.body.textContent).toContain('guest@gmail.test');
});

it('exchanges the Google code once under StrictMode and signs an existing account in (200)', async () => {
  vi.useFakeTimers();
  request.mockResolvedValueOnce(loginResponse('c-google'));
  request.mockResolvedValue(Response.json({ data: { items: [], nextCursor: null } }));

  await openGoogleCallback();

  expect(googleExchanges()).toHaveLength(1);
  expect(googleExchanges()[0][1]?.signal?.aborted).toBe(false);
  expect(sessionStore.getRefreshToken()).toBe('refresh-c-google');
  expect(window.location.pathname).toBe('/');
  expect(document.body.textContent).not.toContain('Signing in with Google');
});

async function submitGoogleProfile(phone: string) {
  await act(async () => {
    input('phone').value = phone;
    input('birthday').value = '2000-06-15';
    const country = document.querySelector<HTMLSelectElement>('#countryOfResidence')!;
    country.value = 'VN';
    country.dispatchEvent(new Event('change', { bubbles: true }));
  });
  await act(async () => {
    document.querySelector<HTMLButtonElement>('button[type="submit"]')!.click();
    await vi.advanceTimersByTimeAsync(0);
  });
}

function googleRegistrationRequired() {
  return Response.json({ data: {
    status: 'REGISTRATION_REQUIRED', registrationToken: 'reg-1', registrationTokenExpiresAt: '2030-01-01T00:00:00Z',
    email: 'guest@gmail.test', displayName: 'Guest', requiredFields: ['phone', 'countryOfResidence', 'birthday'],
  } }, { status: 202 });
}

it('shows an email conflict from Google registration with a way back to sign-in', async () => {
  vi.useFakeTimers();
  request
    .mockResolvedValueOnce(googleRegistrationRequired())
    .mockResolvedValueOnce(Response.json({ error: {
      code: 'EMAIL_ALREADY_IN_USE', message: 'This email is already registered. Sign in with your password instead.',
      retryable: false, fieldErrors: [{ field: 'email', message: 'This email is already registered. Sign in with your password instead.' }],
    } }, { status: 409 }));

  await openGoogleCallback();
  await submitGoogleProfile('+84912345678');

  expect(request.mock.calls.filter(([url]) => url === '/api/v1/auth/google/register')).toHaveLength(1);
  expect(document.querySelector('[role="alert"]')?.textContent)
    .toContain('This email is already registered. Sign in with your password instead.');
  expect(document.querySelector('a[href="/login"]')?.textContent).toBe('Back to sign in');
});

it('keeps a Google registration error for an editable field next to that field', async () => {
  vi.useFakeTimers();
  request
    .mockResolvedValueOnce(googleRegistrationRequired())
    .mockResolvedValueOnce(Response.json({ error: {
      code: 'PHONE_ALREADY_IN_USE', message: 'This phone number is already registered.',
      retryable: false, fieldErrors: [{ field: 'phone', message: 'This phone number is already registered.' }],
    } }, { status: 409 }));

  await openGoogleCallback();
  await submitGoogleProfile('+84912345678');

  expect(document.querySelector('#phone-error')?.textContent).toBe('This phone number is already registered.');
  expect(document.body.textContent).toContain('Complete your details');
});