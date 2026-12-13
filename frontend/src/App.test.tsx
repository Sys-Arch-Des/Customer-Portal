// @vitest-environment happy-dom
import { act } from 'react';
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
  vi.unstubAllGlobals();
});

async function open(path: string) {
  window.history.replaceState(null, '', path);
  await act(async () => root.render(<App />));
}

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
    '/api/v1/auth/refresh', '/api/v1/customers/me', '/api/v1/reviews/me',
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
