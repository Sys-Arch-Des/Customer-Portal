// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { App } from '../../App';
import { clock } from '../search/criteria';
import { checkoutRedirect } from './hooks/useQuoteHold';
import { holdTime } from './ui/format';

const request = vi.fn<typeof fetch>();
let root: Root;
let routes: Record<string, (init: RequestInit) => Response>;
const query = 'country=VN&city=dalat&checkIn=2027-01-18&checkOut=2027-01-20&adults=2&children=0&rooms=1';
const room = {
  roomId: 'r-1', name: 'Double room', roomType: 'DOUBLE_BED', providerId: 'p-1', capacity: 2,
  availableQuantity: 1, pricePerNight: { amount: 2250, currency: 'USD' }, amenities: ['FREE_WIFI'],
  branchAddress: '1 Pine Road', images: [], description: 'A quiet double room.',
};
const inTenMinutes = () => new Date(Date.now() + 10 * 60_000).toISOString();
const quote = (overrides: Record<string, unknown> = {}) => ({
  quoteId: 'q-1', quoteRequestId: 'qr-1', roomId: 'r-1', providerId: 'p-1', checkIn: '2027-01-18',
  checkOut: '2027-01-20', quantity: 1, adults: 2, children: 0, membership: 'PREMIUM', discountPackageId: 'd-1',
  subtotalAmount: { amount: 5000, currency: 'USD' }, discountAmount: { amount: 500, currency: 'USD' },
  totalAmount: { amount: 4500, currency: 'USD' }, expiresAt: inTenMinutes(), holdStatus: 'HELD', ...overrides,
});

const result = (data: unknown, status = 200) => Response.json({ data }, { status });
const failure = (status: number, code: string) => Response.json({ error: { code, message: code, retryable: status === 503 } }, { status });
const calls = (method: string, path: string) => request.mock.calls.filter(([input, init]) =>
  (init?.method ?? 'GET') === method && new URL(String(input), 'https://test.invalid').pathname === path);
const text = () => document.body.textContent ?? '';
const click = async (element: Element | null) => act(async () => (element as HTMLElement).click());
const byText = (selector: string, copy: string) =>
  [...document.querySelectorAll(selector)].find(node => node.textContent?.trim() === copy) ?? null;

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.spyOn(clock, 'today').mockReturnValue('2027-01-10'); // keeps the 18–20 Jan stays in the future
  vi.stubGlobal('IntersectionObserver', undefined);
  routes = {
    'GET /api/v1/rooms/r-1': () => result(room),
    'GET /api/v1/providers/p-1/rooms': () => result({ provider: { providerId: 'p-1', name: 'Pine House Đà Lạt' }, rooms: [room] }),
    'POST /api/v1/auth/refresh': () => result({ accessToken: 'jwe', accessTokenExpiresAt: inTenMinutes() }),
    'GET /api/v1/customers/me': () => result({ customerId: 'c-1' }),
  };
  vi.stubGlobal('fetch', request.mockReset().mockImplementation(async (input, init) => {
    const key = (init?.method ?? 'GET') + ' ' + new URL(String(input), 'https://test.invalid').pathname;
    const route = routes[key];
    if (!route) throw new Error('Unexpected request ' + key);
    return route(init ?? {});
  }));
  sessionStorage.clear();
  root = createRoot(document.body.appendChild(document.createElement('div')));
});

afterEach(() => {
  act(() => root.unmount());
  document.body.replaceChildren();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

async function open(path: string, signedIn = true) {
  if (signedIn) sessionStorage.setItem('cp.refreshToken', 'refresh');
  window.history.replaceState(null, '', path);
  await act(async () => root.render(<App />));
  await act(async () => { await new Promise(resolve => setTimeout(resolve, 0)); });
}

async function choose(id: string, value: string) {
  const select = document.querySelector<HTMLSelectElement>('#' + id)!;
  await act(async () => {
    select.value = value;
    select.dispatchEvent(new Event('change', { bubbles: true }));
  });
}

async function requestQuote() {
  await act(async () => document.querySelector<HTMLFormElement>('.bk-form')!.requestSubmit());
}

it('offers booking from the room and asks a guest to sign in first', async () => {
  await open('/rooms/r-1?' + query, false);
  const select = byText('a', 'Select rooms and guests') as HTMLAnchorElement;
  expect(select.getAttribute('href')).toBe('/rooms/r-1/book?' + query);
  expect(text()).toContain('Booking as a guest');

  await click(select);
  expect(document.querySelector('h1')?.textContent).toBe('Sign in to book');
  expect(text()).toContain('After signing in, you’ll return to the room you selected.');
  expect(byText('button', 'Sign in and continue')).not.toBeNull();
  expect((byText('a', 'Back to room') as HTMLAnchorElement).getAttribute('href')).toBe('/rooms/r-1?' + query);
});

it.each(['checkIn=2027-01-09&checkOut=2027-01-11', 'checkIn=2027-01-10&checkOut=2027-02-10'])(
  'asks for valid dates before loading the room on a booking link with %s', async dates => {
    await open('/rooms/r-1/book?country=VN&city=dalat&' + dates + '&adults=2&children=0&rooms=1');
    expect(document.querySelector('[role=alert]')?.textContent).toContain('Choose your stay dates first.');
    expect(calls('GET', '/api/v1/rooms/r-1')).toHaveLength(0);
  });

it('checks the party, requests a quote and shows the member price with its hold', async () => {
  const held = quote();
  routes['POST /api/v1/booking-quotes'] = () => result(held);
  await open('/rooms/r-1/book?' + query);

  expect(document.querySelector('h1')?.textContent).toBe('Select rooms and guests');
  expect(document.querySelector('.bk-intro p')?.textContent).toBe('Pine House Đà Lạt · Double room · 18–20 Jan 2027');
  expect(document.querySelector('aside .bk-details')?.textContent).toContain('Double room · 2 adults');
  expect(document.querySelector('aside .bk-details')?.textContent).toContain('18–20 Jan 2027 · 2 nights');
  expect(document.querySelector('aside .bk-details')?.textContent).toContain('US$45.00');

  await choose('stay-adults', '1');
  await choose('stay-rooms', '2');
  await requestQuote();
  expect(document.querySelector('h1')?.textContent).toBe('Check your guest count');
  expect(document.querySelector('#stay-rooms-error')?.textContent).toBe('Select no more rooms than the total number of guests.');
  expect(calls('POST', '/api/v1/booking-quotes')).toHaveLength(0);

  await choose('stay-rooms', '1');
  await choose('stay-adults', '2');
  await requestQuote();
  const [, init] = calls('POST', '/api/v1/booking-quotes')[0];
  const body = JSON.parse(String(init!.body));
  expect(body).toMatchObject({ roomId: 'r-1', checkIn: '2027-01-18', checkOut: '2027-01-20', quantity: 1, adults: 2, children: 0 });
  expect(body.quoteRequestId).toMatch(/^[0-9a-f-]{36}$/);
  expect(new Headers(init!.headers).get('Authorization')).toBe('Bearer jwe');

  expect(window.location.pathname).toBe('/booking-quotes/q-1');
  expect(document.querySelector('h1')?.textContent).toBe('Review your member price');
  expect(document.querySelector('.bk-intro p')?.textContent).toBe('Pine House Đà Lạt · Double room · Active Premium');
  const details = document.querySelector('.bk-details')!.textContent;
  expect(details).toContain('Rooms and guests1 room · 2 adults');
  expect(details).toContain('Room subtotalUS$50.00');
  expect(details).toContain('Premium discount−US$5.00');
  expect(details).toContain('Total with discountUS$45.00');
  expect(document.querySelector('.bk-notice h2')?.textContent).toBe('Room held until ' + holdTime(held.expiresAt));
  expect(text()).toContain('The discounted price is included in this quote.');
});

it('retries an unconfirmed quote with the same request ID and starts a new one after a change', async () => {
  routes['POST /api/v1/booking-quotes'] = () => failure(503, 'QUOTE_TEMPORARILY_UNAVAILABLE');
  await open('/rooms/r-1/book?' + query);
  await requestQuote();
  expect(document.querySelector('[role=alert]')?.textContent).toContain('can’t confirm a price right now');
  expect(byText('button', 'Try again')).not.toBeNull();
  await requestQuote();
  await choose('stay-children', '1');
  await requestQuote();
  const ids = calls('POST', '/api/v1/booking-quotes').map(([, init]) => JSON.parse(String(init!.body)).quoteRequestId);
  expect(ids).toHaveLength(3);
  expect(ids[1]).toBe(ids[0]);
  expect(ids[2]).not.toBe(ids[0]);
});

it('shows the unavailable room when the property cannot hold it', async () => {
  routes['POST /api/v1/booking-quotes'] = () => failure(409, 'QUOTE_NOT_AVAILABLE');
  await open('/rooms/r-1/book?' + query);
  await requestQuote();
  expect(document.querySelector('h1')?.textContent).toBe('This room is unavailable');
  expect(text()).toContain('At least one night of this stay is no longer available.');
  expect((byText('a', 'See other rooms') as HTMLAnchorElement).getAttribute('href')).toBe('/providers/p-1/rooms?' + query);
});

it('starts checkout once per quote and reuses the Idempotency-Key on retry', async () => {
  routes['POST /api/v1/booking-quotes'] = () => result(quote({ membership: 'STANDARD', discountPackageId: null,
    subtotalAmount: { amount: 4500, currency: 'USD' }, discountAmount: { amount: 0, currency: 'USD' } }));
  let outage = true;
  routes['POST /api/v1/bookings'] = () => outage ? failure(503, 'PAYMENT_TEMPORARILY_UNAVAILABLE') : result({
    orderId: 'o-1', cpPaymentId: 'pay-1', quoteId: 'q-1', paymentProvider: 'PAYPAL', orderStatus: 'PAYMENT_PENDING',
    paymentStatus: 'PAYER_ACTION_REQUIRED', checkoutUrl: 'https://www.sandbox.paypal.com/checkoutnow?token=T',
    expiresAt: inTenMinutes() }, 202);
  const redirect = vi.spyOn(checkoutRedirect, 'open').mockImplementation(() => {});
  await open('/rooms/r-1/book?' + query);
  await requestQuote();

  expect(document.querySelector('h1')?.textContent).toBe('Review your room hold');
  expect(document.querySelector('.bk-details')!.textContent).toContain('Quoted totalUS$45.00');
  expect(text()).toContain('Pay before the hold expires.');
  await click(byText('button', 'Continue to checkout'));
  expect(document.querySelector('[role=alert]')?.textContent).toContain('Checkout is temporarily unavailable');
  expect(redirect).not.toHaveBeenCalled();

  outage = false;
  await click(byText('button', 'Continue to checkout'));
  const orders = calls('POST', '/api/v1/bookings');
  expect(orders).toHaveLength(2);
  const keys = orders.map(([, init]) => new Headers(init!.headers).get('Idempotency-Key'));
  expect(keys[0]).toMatch(/^checkout-/);
  expect(keys[1]).toBe(keys[0]);
  expect(JSON.parse(String(orders[0][1]!.body))).toEqual({ quoteId: 'q-1', quoteRequestId: 'qr-1', paymentProvider: 'PAYPAL' });
  expect(redirect).toHaveBeenCalledWith('https://www.sandbox.paypal.com/checkoutnow?token=T');
});

it('replaces an expired hold with a new-quote prompt', async () => {
  routes['POST /api/v1/booking-quotes'] = () => result(quote({ expiresAt: new Date(Date.now() - 1000).toISOString(),
    holdStatus: 'EXPIRED' }));
  await open('/rooms/r-1/book?' + query);
  await requestQuote();
  expect(document.querySelector('h1')?.textContent).toBe('Your room hold expired');
  expect(text()).toContain('Check current availability before starting a new payment.');
  expect((byText('a', 'Check availability') as HTMLAnchorElement).getAttribute('href')).toBe('/rooms/r-1?' + query);
  expect(byText('button', 'Continue to checkout')).toBeNull();
});

it('formats the hold deadline in Indochina Time', () => {
  expect(holdTime('2026-12-01T07:38:00Z')).toBe('14:38 ICT');
});
