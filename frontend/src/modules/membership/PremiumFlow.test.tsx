// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { App } from '../../App';
import { checkoutRedirect } from '../bookings/hooks/useQuoteHold';

const request = vi.fn<typeof fetch>();
const checkoutUrl = 'https://www.sandbox.paypal.com/checkoutnow?token=T';
const price = { amount: 10000, currency: 'USD' };
let root: Root;
let routes: Record<string, () => Response>;
let customers = 0;
let customerId: string;

const result = (data: unknown, status = 200) => Response.json({ data }, { status });
const failure = (status: number, code: string, message = code) =>
  Response.json({ error: { code, message, retryable: status === 503 } }, { status });
const standard = () => result({ customerId, membership: 'STANDARD', status: 'ACTIVE', startsAt: null,
  premiumUntil: null, amountPaid: null });
const premium = () => result({ customerId, membership: 'PREMIUM', status: 'ACTIVE', startsAt: '2027-01-10T02:00:00Z',
  premiumUntil: '2099-01-10T02:00:00Z', amountPaid: price });
const payment = (status: string, more = {}) => () => result({ paymentId: 'pay-1', businessType: 'MEMBERSHIP', status,
  baseAmount: price, failureCode: null, checkoutUrl: null, ...more });
const calls = (method: string, path: string) => request.mock.calls.filter(([url, init]) =>
  (init?.method ?? 'GET') === method && url === path);
const title = () => document.querySelector('h1')?.textContent;
const text = () => document.body.textContent ?? '';
const press = async (copy: string) => act(async () => [...document.querySelectorAll<HTMLElement>('main a, main button')]
  .find(node => node.textContent === copy)!.click());

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
  customerId = 'c-' + ++customers; // a new customer, so the badge of an earlier test is not reused
  routes = {
    'POST /api/v1/auth/refresh': () => result({ accessToken: 'jwe',
      accessTokenExpiresAt: new Date(Date.now() + 900_000).toISOString() }),
    'GET /api/v1/customers/me': () => result({ customerId }),
    'GET /api/v1/memberships/me': standard,
  };
  vi.stubGlobal('fetch', request.mockReset().mockImplementation(async (url, init) => {
    const route = routes[(init?.method ?? 'GET') + ' ' + url];
    if (!route) throw new Error('Unexpected request ' + url);
    return route();
  }));
  sessionStorage.setItem('cp.refreshToken', 'refresh');
  root = createRoot(document.body.appendChild(document.createElement('div')));
});

afterEach(() => {
  act(() => root.unmount());
  document.body.replaceChildren();
  sessionStorage.clear();
  vi.useRealTimers();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

async function wait(ms = 0) {
  await act(async () => { await vi.advanceTimersByTimeAsync(ms); });
}

async function open(path: string) {
  window.history.replaceState(null, '', path);
  await act(async () => root.render(<App />));
  await wait();
}

it('takes a Standard customer from the offer to PayPal and sends no price', async () => {
  const redirect = vi.spyOn(checkoutRedirect, 'open').mockImplementation(() => {});
  routes['POST /api/v1/memberships/purchases'] = () => result({ purchaseId: 'mp-1', paymentId: 'pay-1',
    membership: 'STANDARD', baseAmount: price, checkoutUrl, expiresAt: '2099-01-01T00:00:00Z' }, 202);
  await open('/membership');
  expect(title()).toBe('RoomScanner Premium');
  expect(document.querySelector('nav [aria-current]')?.textContent).toBe('Membership');
  expect(text()).toContain('US$100.00 / year');
  expect(document.querySelector('.stay-premium')).toBeNull();

  await press('Get Premium');
  expect(title()).toBe('Buy Premium');
  await press('Continue to PayPal');
  expect(title()).toBe('Continue to PayPal');
  expect(redirect).not.toHaveBeenCalled();
  await press('Open PayPal');

  expect(redirect).toHaveBeenCalledWith(checkoutUrl);
  const [[, init]] = calls('POST', '/api/v1/memberships/purchases');
  expect(JSON.parse(String(init!.body))).toEqual({ paymentProvider: 'PAYPAL' });
});

it('keeps the customer on the purchase after an outage and opens the membership if Premium is active', async () => {
  routes['POST /api/v1/memberships/purchases'] = () => failure(503, 'PAYMENT_TEMPORARILY_UNAVAILABLE');
  await open('/membership/buy');
  await press('Continue to PayPal');
  expect(document.querySelector('[role=alert]')?.textContent).toContain('Checkout is temporarily unavailable');

  routes['POST /api/v1/memberships/purchases'] = () => failure(409, 'PREMIUM_ALREADY_ACTIVE');
  routes['GET /api/v1/memberships/me'] = premium;
  await press('Continue to PayPal');
  await wait();
  expect(window.location.pathname).toBe('/membership');
  expect(title()).toBe('Your Premium membership');
});

it('shows the active period, the amount paid and the Premium badge', async () => {
  routes['GET /api/v1/memberships/me'] = premium;
  await open('/membership');
  const details = document.querySelector('.bk-details')!.textContent;
  expect(details).toContain('Started10 Jan 2027');
  expect(details).toContain('Access until10 Jan 2099');
  expect(details).toContain('Amount paidUS$100.00');
  expect(document.querySelector('.stay-header .stay-premium')?.textContent).toBe('Premium');
});

it('stays on checking after a paid return until the server says Premium', async () => {
  routes['GET /api/v1/payments/pay-1'] = payment('PAYMENT_PENDING');
  await open('/payments/pay-1');
  expect(title()).toBe('We’re checking your payment');
  expect(text()).toContain('Current accessStandard');

  routes['GET /api/v1/payments/pay-1'] = payment('SUCCEEDED');
  await wait(3000);
  expect(title()).toBe('We’re checking your payment');

  routes['GET /api/v1/memberships/me'] = premium;
  await wait(3000);
  expect(title()).toBe('Your Premium membership');
  const reads = calls('GET', '/api/v1/payments/pay-1').length;
  await wait(30_000);
  expect(calls('GET', '/api/v1/payments/pay-1')).toHaveLength(reads);
});

it('stops checking by itself after a minute and checks again on request', async () => {
  routes['GET /api/v1/payments/pay-1'] = payment('UNKNOWN_REQUIRES_RECONCILIATION');
  await open('/payments/pay-1');
  for (let i = 0; i < 25; i++) await wait(3000);
  expect(calls('GET', '/api/v1/payments/pay-1')).toHaveLength(21);
  await press('Check status');
  expect(calls('GET', '/api/v1/payments/pay-1')).toHaveLength(22);
});

it.each([
  ['FAILED', 'INSTRUMENT_DECLINED', 'Premium payment was declined'],
  ['FAILED', 'PAYER_CANCELLED', 'Premium payment was cancelled'],
  ['EXPIRED', 'CHECKOUT_EXPIRED', 'Premium checkout expired'],
  ['REFUNDED', null, 'Premium payment was returned'],
])('explains a %s payment (%s) and offers a new checkout', async (status, failureCode, heading) => {
  routes['GET /api/v1/payments/pay-1'] = payment(status, { failureCode });
  await open('/payments/pay-1');
  expect(title()).toBe(heading);
  expect(text()).toContain('Your account is still on Standard.');
  await press('Try again');
  expect(window.location.pathname).toBe('/membership/buy');
});

it('lets the customer finish a payment that PayPal still waits for', async () => {
  const redirect = vi.spyOn(checkoutRedirect, 'open').mockImplementation(() => {});
  routes['GET /api/v1/payments/pay-1'] = payment('PAYER_ACTION_REQUIRED', { checkoutUrl });
  await open('/payments/pay-1');
  await press('Open PayPal');
  expect(redirect).toHaveBeenCalledWith(checkoutUrl);
});

it('does not guess when the payment is unknown, unreachable or for a booking', async () => {
  routes['GET /api/v1/payments/gone'] = () => failure(404, 'PAYMENT_NOT_FOUND');
  await open('/payments/gone');
  expect(text()).toContain('We couldn’t find this payment');

  await act(async () => root.render(null));
  routes['GET /api/v1/payments/pay-1'] = () => failure(503, 'SERVICE_UNAVAILABLE');
  await open('/payments/pay-1');
  expect(document.querySelector('[role=alert]')?.textContent).toContain('We couldn’t check your payment.');

  routes['GET /api/v1/payments/pay-1'] = payment('SUCCEEDED', { businessType: 'BOOKING',
    businessId: 'o-1', gatewayAmount: price });
  await press('Try again');
  await wait();
  expect(text()).toContain('Payment status'); // the booking page of M2-42
  expect(text()).not.toContain('Premium');
});
