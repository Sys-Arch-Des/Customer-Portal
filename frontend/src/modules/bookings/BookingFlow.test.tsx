// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { App } from '../../App';
import { clock } from '../search/criteria';
import { checkoutRedirect, openPayPal } from './hooks/useQuoteHold';
import * as updates from './services/bookingUpdates';
import { forgetExchangeRates } from '../payments/services/exchangeRateService';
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
  forgetExchangeRates();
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

it('never opens a local quote for a partner room with the same ID', async () => {
  await open('/rooms/r-1/book?' + query + '&platformId=platform-sq1-pp');
  expect(text()).toContain('Partner bookings are not available yet');
  expect(byText('a', 'Back to room')?.getAttribute('href')).toBe('/rooms/r-1?' + query + '&platformId=platform-sq1-pp');
  expect(calls('GET', '/api/v1/rooms/r-1')).toHaveLength(0);
  expect(document.querySelector('.bk-form')).toBeNull();
});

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
  routes['GET /api/v1/payments/providers'] = () => result({ items: [{ provider: 'PAYPAL', available: true }] });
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
  expect(String(calls('GET', '/api/v1/payments/providers')[0][0])).toContain('?purpose=BOOKING&quoteId=q-1');
  expect(calls('POST', '/api/v1/bookings')).toHaveLength(0);
  await click(byText('button', 'Continue to PayPal'));
  expect(document.querySelector('[role=alert]')?.textContent).toContain('Checkout is temporarily unavailable');
  expect(redirect).not.toHaveBeenCalled();

  outage = false;
  await click(byText('button', 'Continue to PayPal'));
  const orders = calls('POST', '/api/v1/bookings');
  expect(orders).toHaveLength(2);
  const keys = orders.map(([, init]) => new Headers(init!.headers).get('Idempotency-Key'));
  expect(keys[0]).toMatch(/^checkout-/);
  expect(keys[1]).toBe(keys[0]);
  expect(JSON.parse(String(orders[0][1]!.body))).toEqual({ quoteId: 'q-1', quoteRequestId: 'qr-1', paymentProvider: 'PAYPAL' });
  expect(redirect).toHaveBeenCalledWith('https://www.sandbox.paypal.com/checkoutnow?token=T');
});

it('shows a VND quote with its USD estimate and says PayPal charges USD (D28)', async () => {
  const vnd = (amount: number) => ({ amount, currency: 'VND' });
  routes['POST /api/v1/booking-quotes'] = () => result(quote({ membership: 'STANDARD', discountPackageId: null,
    subtotalAmount: vnd(1_143_000), discountAmount: vnd(0), totalAmount: vnd(1_143_000) }));
  routes['GET /api/v1/payments/exchange-rates'] = () => result({ baseCurrency: 'USD', currency: 'VND', rate: 25400,
    source: 'FIXED', expiresAt: null });
  routes['GET /api/v1/payments/providers'] = () => result({ items: [{ provider: 'PAYPAL', available: true }] });
  await open('/rooms/r-1/book?' + query);
  await requestQuote();

  expect(document.querySelector('.bk-details')!.textContent).toContain('Quoted total1,143,000 VND≈ US$45.00');
  await click(byText('button', 'Continue to checkout'));
  const option = document.querySelector('.bk-options label')!.textContent;
  expect(option).toBe('PayPalPay once in USD≈ US$45.001,143,000 VND');
  expect(document.querySelector('.bk-notice')!.textContent).toContain(
    'PayPal charges about US$45.00 for 1,143,000 VND (1 USD = 25,400 VND). The exact USD amount is');
  expect(String(calls('GET', '/api/v1/payments/exchange-rates')[0][0])).toContain('?currency=VND');
  expect(calls('GET', '/api/v1/payments/exchange-rates')).toHaveLength(1);
  liveView();
  await reviewAttempt('/api/v1/bookings', 'Review PayPal amount');
});

async function reviewAttempt(path: string, label: string) {
  const redirect = vi.spyOn(checkoutRedirect, 'open').mockImplementation(() => {});
  const checkoutUrl = 'https://www.sandbox.paypal.com/checkoutnow?token=locked';
  routes['POST ' + path] = () => result({ orderId: 'o-1', cpPaymentId: 'locked', quoteId: 'q-1',
    paymentStatus: 'PAYER_ACTION_REQUIRED', orderStatus: 'PAYMENT_PENDING', paymentProvider: 'PAYPAL',
    checkoutUrl, expiresAt: inTenMinutes() }, 202);
  routes['GET /api/v1/bookings/o-1'] = () => result({ ...order, orderStatus: 'PAYMENT_PENDING',
    bookingId: null, reservationStatus: null });
  routes['GET /api/v1/payments/locked'] = () => result({ ...payment, paymentId: 'locked',
    status: 'PAYER_ACTION_REQUIRED', checkoutUrl, expiresAt: inTenMinutes(),
    baseAmount: { amount: 1143000, currency: 'VND' }, gatewayAmount: { amount: 4436, currency: 'USD' },
    fxQuote: { baseCurrency: 'VND', gatewayCurrency: 'USD', rate: 25770.00000001, source: 'VIETCOMBANK' } });
  await click(byText('button', label));
  expect(redirect).not.toHaveBeenCalled();
  expect(text()).toContain('PayPal amount US$44.36 · 1 USD = 25,770.00000001 VND');
  await click(byText('button', 'Open PayPal'));
  expect(redirect).toHaveBeenCalledExactlyOnceWith(checkoutUrl);
  expect(calls('POST', path)).toHaveLength(1);
}

it('reviews the new locked rate before opening a retried VND payment', async () => {
  pendingAttempt('FAILED', inTenMinutes());
  routes['GET /api/v1/payments/retry'] = () => result({ ...payment, paymentId: 'retry',
    status: 'FAILED', expiresAt: inTenMinutes(), baseAmount: { amount: 1143000, currency: 'VND' } });
  await open('/payments/retry');
  await reviewAttempt('/api/v1/bookings/o-1/payment-attempts', 'Try PayPal again');
});

it('shows a USD quote alone when the display rate is unavailable', async () => {
  routes['POST /api/v1/booking-quotes'] = () => result(quote({ membership: 'STANDARD', discountPackageId: null,
    subtotalAmount: { amount: 4500, currency: 'USD' }, discountAmount: { amount: 0, currency: 'USD' } }));
  routes['GET /api/v1/payments/exchange-rates'] = () => failure(503, 'SERVICE_UNAVAILABLE');
  await open('/rooms/r-1/book?' + query);
  await requestQuote();
  expect(document.querySelector('.bk-details')!.textContent).toContain('Quoted totalUS$45.00');
  expect(document.querySelector('.money-converted')).toBeNull();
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

it('links to My bookings instead of retrying release when the quote already has an order', async () => {
  routes['POST /api/v1/booking-quotes'] = () => result(quote());
  routes['POST /api/v1/booking-quotes/q-1/release'] = () => failure(409, 'ORDER_IN_PROGRESS');
  await open('/rooms/r-1/book?' + query);
  await requestQuote();
  await click(byText('button', 'Release room hold'));
  expect(text()).toContain('Checkout has already started');
  expect(byText('button', 'Release room hold')).toBeNull();
  expect(byText('button', 'Continue to checkout')).toBeNull();
  expect(document.querySelector('main a[href="/bookings"]')).not.toBeNull();
  expect(text()).not.toContain('Check your connection');
});

it('returns to the room with the edited party from the released quote', async () => {
  routes['POST /api/v1/booking-quotes'] = () => result(quote({ adults: 1, children: 1, quantity: 2 }));
  routes['POST /api/v1/booking-quotes/q-1/release'] = () => result({ holdStatus: 'RELEASED' });
  await open('/rooms/r-1/book?' + query);
  await choose('stay-adults', '1');
  await choose('stay-children', '1');
  await choose('stay-rooms', '2');
  await requestQuote();
  await click(byText('button', 'Release room hold'));
  await click(byText('a', 'Back to room'));
  expect(location.pathname + location.search).toBe('/rooms/r-1?' +
    query.replace('adults=2&children=0&rooms=1', 'adults=1&children=1&rooms=2'));
});

it('requires explicit release before returning to the room and keeps the stay after a retry', async () => {
  routes['POST /api/v1/booking-quotes'] = () => result(quote());
  const release = 'POST /api/v1/booking-quotes/q-1/release';
  routes[release] = () => failure(503, 'UNAVAILABLE');
  await open('/rooms/r-1/book?' + query);
  await requestQuote();
  expect(byText('a', 'Back to room')).toBeNull();
  expect(calls('POST', '/api/v1/booking-quotes/q-1/release')).toHaveLength(0);
  await click(byText('button', 'Release room hold'));
  expect(text()).toContain('confirm the release');
  expect(byText('a', 'Back to room')).toBeNull();
  routes[release] = () => result({ holdStatus: 'RELEASE_REQUESTED' }, 202);
  await click(byText('button', 'Release room hold'));
  expect(byText('button', 'Continue to checkout')).toBeNull();
  await click(byText('a', 'Back to room'));
  expect(location.pathname + location.search).toBe('/rooms/r-1?' + query);
  expect(calls('POST', '/api/v1/bookings')).toHaveLength(0);
});

it('explains an unavailable provider and releases the hold without creating an order', async () => {
  routes['POST /api/v1/booking-quotes'] = () => result(quote());
  routes['GET /api/v1/payments/providers'] = () => result({ items: [], unavailableReason: 'AMOUNT_BELOW_MINIMUM' });
  routes['POST /api/v1/booking-quotes/q-1/release'] = () => result({ holdStatus: 'RELEASE_REQUESTED' }, 202);
  await open('/rooms/r-1/book?' + query);
  await requestQuote();
  await click(byText('button', 'Continue to checkout'));
  expect(text()).toContain('below the minimum');
  await click(byText('button', 'Release room hold'));
  expect(text()).toContain('Release requested');
  expect(calls('POST', '/api/v1/bookings')).toHaveLength(0);
});

const order = {
  orderId: 'o-1', orderStatus: 'BOOKING_ACCEPTED', reservationStatus: 'APPROVED', bookingId: 'b-1',
  paymentId: 'pay-1', providerName: 'Pine House', roomName: 'Double', checkIn: '2027-01-18',
  checkOut: '2027-01-20', adults: 2, children: 0, quantity: 1, group: 'PENDING_AND_ACTIVE',
};
const payment = {
  paymentId: 'pay-1', businessId: 'o-1', businessType: 'BOOKING', provider: 'PAYPAL', status: 'SUCCEEDED',
  gatewayAmount: { amount: 4500, currency: 'USD' },
};

function liveView() {
  let push!: () => void;
  const stop = vi.fn();
  vi.spyOn(updates, 'subscribeBookings').mockImplementation(refresh => {
    push = refresh;
    return stop;
  });
  routes['GET /api/v1/bookings/o-1'] = () => result(order);
  routes['GET /api/v1/payments/pay-1'] = () => result(payment);
  return { push: () => act(async () => push()), stop };
}

it('groups every page by the server decision and updates after a notification', async () => {
  const live = liveView();
  let changed = false;
  let page = 0;
  routes['GET /api/v1/bookings'] = () => ++page % 2
    ? result({ items: [{ ...order, providerName: changed ? 'Updated stay' : 'Pine House' }], nextCursor: 'a+b' })
    : result({ items: [
      { ...order, orderId: 'o-2', providerName: 'Second stay', group: 'NOT_REVIEWED' },
      { ...order, orderId: 'o-3', providerName: 'Third stay', group: 'PAST' },
    ], nextCursor: null });
  await open('/bookings');
  expect(text()).toContain('Pine House');
  expect(String(calls('GET', '/api/v1/bookings')[1][0])).toContain('cursor=a%2Bb');
  changed = true;
  await live.push();
  expect(text()).toContain('Updated stay');
  const groups = document.querySelectorAll('.bk-groups button');
  await click(groups[1]);
  expect(text()).toContain('Second stay');
  expect(byText('a', 'Write a review')?.getAttribute('href')).toBe('/reviews/new');
  await click(groups[2]);
  expect(text()).toContain('Third stay');
  await click(byText('a', 'My reviews'));
  expect(live.stop).toHaveBeenCalledOnce();
});

it('ignores PSP query claims, blocks a second payment and re-reads verified status on a push', async () => {
  const live = liveView();
  routes['GET /api/v1/payments/pay-1'] = () => result({ ...payment, status: 'UNKNOWN_REQUIRES_RECONCILIATION' });
  routes['GET /api/v1/bookings/o-1'] = () => result({ ...order, orderStatus: 'PAYMENT_PENDING', reservationStatus: null });
  await open('/payments/pay-1?success=true&status=SUCCEEDED');
  expect(text()).toContain('Avoid making another payment');
  expect(text()).not.toContain('Payment received');
  expect(byText('button', 'Try PayPal again')).toBeNull();
  routes['GET /api/v1/payments/pay-1'] = () => result(payment);
  routes['GET /api/v1/bookings/o-1'] = () => result(order);
  await live.push();
  expect(text()).toContain('Payment received');
  expect(text()).toContain('ReservationApproved');
  expect(text()).toContain('Return paymentNot reported');
});

it('shows the VND total and the USD PayPal charged at the locked rate', async () => {
  liveView();
  routes['GET /api/v1/payments/pay-1'] = () => result({ ...payment, baseAmount: { amount: 1_143_000, currency: 'VND' },
    fxQuote: { baseCurrency: 'VND', gatewayCurrency: 'USD', rate: 25400, source: 'FIXED', fxQuoteId: null } });
  await open('/payments/pay-1');
  expect(text()).toContain('Payment amount1,143,000 VNDCharged US$45.00 · 1 USD = 25,400 VND');
});

it('names the Vietcombank rate locked for the attempt', async () => {
  liveView();
  routes['GET /api/v1/payments/pay-1'] = () => result({ ...payment, gatewayAmount: { amount: 4436, currency: 'USD' },
    baseAmount: { amount: 1_143_000, currency: 'VND' },
    fxQuote: { baseCurrency: 'VND', gatewayCurrency: 'USD', rate: 25770, source: 'VIETCOMBANK', fxQuoteId: null } });
  await open('/payments/pay-1');
  expect(text()).toContain('1,143,000 VNDCharged US$44.36 · 1 USD = 25,770 VND, Vietcombank transfer rate');
});

it('does not call an unpaid converted attempt charged', async () => {
  liveView();
  routes['GET /api/v1/payments/pay-1'] = () => result({ ...payment, status: 'FAILED', failureMessage: 'Cancelled',
    baseAmount: { amount: 1_143_000, currency: 'VND' },
    fxQuote: { baseCurrency: 'VND', gatewayCurrency: 'USD', rate: 25400, source: 'FIXED', fxQuoteId: null } });
  routes['GET /api/v1/bookings/o-1'] = () => result({ ...order, orderStatus: 'PAYMENT_PENDING', reservationStatus: null,
    bookingId: null });
  await open('/payments/pay-1');
  expect(text()).toContain('Payment amount1,143,000 VNDPayPal amount US$45.00 · 1 USD = 25,400 VND');
  expect(text()).not.toContain('Charged');
});

it('shows the verified winner when a guest reopens an old failed PayPal return', async () => {
  liveView();
  routes['GET /api/v1/payments/old'] = () => result({ ...payment, paymentId: 'old', status: 'FAILED',
    failureMessage: 'Old card declined' });
  await open('/payments/old');
  expect(text()).toContain('ReservationApproved');
  expect(text()).toContain('Payment received');
  expect(text()).toContain('PaymentSucceeded');
  expect(text()).not.toContain('Old card declined');
  expect(byText('button', 'Try PayPal again')).toBeNull();
});

it('does not display an unrelated winner or fall back to the failed attempt', async () => {
  liveView();
  routes['GET /api/v1/payments/old'] = () => result({ ...payment, paymentId: 'old', status: 'FAILED' });
  routes['GET /api/v1/payments/pay-1'] = () => result({ ...payment, businessId: 'another-order' });
  await open('/payments/old');
  expect(text()).toContain('PaymentUnavailable');
  expect(text()).not.toContain('Your payment failed');
  expect(text()).not.toContain('Payment received');
});

function pendingAttempt(status: string, expiresAt: string) {
  liveView();
  routes['GET /api/v1/bookings/o-1'] = () => result({ ...order, orderStatus: 'PAYMENT_PENDING',
    bookingId: null, reservationStatus: null });
  routes['GET /api/v1/payments/retry'] = () => result({ ...payment, paymentId: 'retry', status, expiresAt,
    checkoutUrl: status === 'PAYER_ACTION_REQUIRED' ? 'https://www.sandbox.paypal.com/checkoutnow?token=T' : null });
}

it('keeps the HTTP-30 retry in My bookings after reopening the older PayPal return', async () => {
  vi.spyOn(checkoutRedirect, 'open').mockImplementation(() => {});
  pendingAttempt('PAYER_ACTION_REQUIRED', inTenMinutes());
  routes['GET /api/v1/payments/pay-1'] = () => result({ ...payment, status: 'FAILED', expiresAt: inTenMinutes() });
  routes['GET /api/v1/bookings'] = () => result({ items: [], nextCursor: null });
  routes['POST /api/v1/bookings/o-1/payment-attempts'] = () => result({ orderId: 'o-1', cpPaymentId: 'retry',
    paymentProvider: 'PAYPAL', expiresAt: inTenMinutes(), checkoutUrl: 'https://www.sandbox.paypal.com/checkoutnow?token=T' }, 202);
  await open('/payments/pay-1');
  await click(byText('button', 'Try PayPal again'));
  await act(async () => root.render(null));
  await open('/payments/pay-1');
  expect(calls('GET', '/api/v1/payments/pay-1').length).toBeGreaterThan(1);
  await click(byText('a', 'My bookings'));
  expect(byText('a', 'Review payment')?.getAttribute('href')).toBe('/payments/retry');
  expect(calls('POST', '/api/v1/bookings/o-1/payment-attempts')).toHaveLength(1);
});

it('reopens the latest failed attempt from My bookings without adding a reservation or starting a payment', async () => {
  pendingAttempt('FAILED', inTenMinutes());
  routes['GET /api/v1/bookings'] = () => result({ items: [], nextCursor: null });
  await open('/payments/retry');
  await click(byText('a', 'My bookings'));
  expect(text()).toContain('Pending and Active 0');
  await click(byText('a', 'Review payment'));
  expect(location.pathname).toBe('/payments/retry');
  expect(byText('button', 'Try PayPal again')).not.toBeNull();
  expect(calls('POST', '/api/v1/bookings/o-1/payment-attempts')).toHaveLength(0);
  routes['GET /api/v1/bookings/o-1'] = () => result(order);
  await click(byText('a', 'My bookings'));
  expect(byText('a', 'Review payment')).toBeNull();
});

it('keeps the list available when the last payment cannot be checked', async () => {
  pendingAttempt('FAILED', inTenMinutes());
  routes['GET /api/v1/bookings'] = () => result({ items: [order], nextCursor: null });
  await open('/payments/retry');
  routes['GET /api/v1/payments/retry'] = () => failure(503, 'UNAVAILABLE');
  await click(byText('a', 'My bookings'));
  expect(text()).toContain('Pine House');
  expect(byText('a', 'Review payment')).toBeNull();
});

it('never offers a payment from another customer or an expired checkout', async () => {
  pendingAttempt('FAILED', new Date(Date.now() - 1000).toISOString());
  routes['GET /api/v1/bookings'] = () => result({ items: [], nextCursor: null });
  sessionStorage.setItem('rs.last-checkout.other-user', 'pay-1');
  await open('/payments/retry');
  const reads = calls('GET', '/api/v1/payments/retry').length;
  await click(byText('a', 'My bookings'));
  expect(calls('GET', '/api/v1/payments/pay-1')).toHaveLength(0);
  expect(calls('GET', '/api/v1/payments/retry').length).toBeGreaterThan(reads);
  expect(byText('a', 'Review payment')).toBeNull();
});

it('blocks PayPal until HTTP-29 supplies the locked rate for a VND payment', async () => {
  pendingAttempt('PAYER_ACTION_REQUIRED', inTenMinutes());
  routes['GET /api/v1/payments/retry'] = () => result({ ...payment, paymentId: 'retry',
    status: 'PAYER_ACTION_REQUIRED', expiresAt: inTenMinutes(), baseAmount: { amount: 1143000, currency: 'VND' },
    checkoutUrl: 'https://www.sandbox.paypal.com/checkoutnow?token=T', fxQuote: null });
  await open('/payments/retry');
  expect(text()).toContain('Payment amount unavailable');
  expect(text()).not.toContain('Open PayPal');
});

it('keeps the return attempt while the pending order still links to the first payment', async () => {
  pendingAttempt('PAYER_ACTION_REQUIRED', inTenMinutes());
  await open('/payments/retry');
  expect(byText('button', 'Open PayPal')).not.toBeNull();
  expect(calls('GET', '/api/v1/payments/pay-1')).toHaveLength(0);
});

it('offers a new quote instead of retrying an expired hold', async () => {
  pendingAttempt('EXPIRED', new Date(Date.now() - 1000).toISOString());
  await open('/payments/retry');
  expect(byText('button', 'Try PayPal again')).toBeNull();
  expect(byText('a', 'Get a new quote')?.getAttribute('href')).toBe('/search');
});

it.each([['FAILED', 'Try PayPal again'], ['PAYER_ACTION_REQUIRED', 'Open PayPal']])(
  'rechecks the deadline on click even if the expiry timer has not fired (%s)', async (status, action) => {
    const redirect = vi.spyOn(checkoutRedirect, 'open').mockImplementation(() => {});
    const deadline = inTenMinutes();
    pendingAttempt(status, deadline);
    await open('/payments/retry');
    vi.spyOn(Date, 'now').mockReturnValue(Date.parse(deadline));
    await click(byText('button', action));
    expect(calls('POST', '/api/v1/bookings/o-1/payment-attempts')).toHaveLength(0);
    expect(redirect).not.toHaveBeenCalled();
    expect(byText('a', 'Get a new quote')).not.toBeNull();
  });

it('removes retry automatically when the hold runs out on an open page', async () => {
  const live = liveView();
  await open('/payments/pay-1');
  vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout'] });
  try {
    const expiresAt = new Date(Date.now() + 1000).toISOString();
    routes['GET /api/v1/bookings/o-1'] = () => result({ ...order, orderStatus: 'PAYMENT_PENDING',
      bookingId: null, reservationStatus: null });
    routes['GET /api/v1/payments/pay-1'] = () => result({ ...payment, status: 'FAILED', expiresAt });
    await live.push();
    expect(byText('button', 'Try PayPal again')).not.toBeNull();
    await act(async () => { await vi.advanceTimersByTimeAsync(1000); });
    expect(byText('button', 'Try PayPal again')).toBeNull();
    expect(byText('a', 'Get a new quote')).not.toBeNull();
  } finally {
    vi.useRealTimers();
  }
});

it('does not redirect to a checkout that expired before HTTP-30 returned', async () => {
  const redirect = vi.spyOn(checkoutRedirect, 'open').mockImplementation(() => {});
  pendingAttempt('FAILED', inTenMinutes());
  routes['POST /api/v1/bookings/o-1/payment-attempts'] = () => result({ orderId: 'o-1',
    paymentProvider: 'PAYPAL', expiresAt: new Date(Date.now() - 1000).toISOString(),
    checkoutUrl: 'https://www.sandbox.paypal.com/checkoutnow?token=retry' }, 202);
  await open('/payments/retry');
  await click(byText('button', 'Try PayPal again'));
  expect(redirect).not.toHaveBeenCalled();
  expect(byText('a', 'Get a new quote')).not.toBeNull();
});

it('stops offering a retry when HTTP-30 reports that the hold expired', async () => {
  pendingAttempt('FAILED', inTenMinutes());
  routes['POST /api/v1/bookings/o-1/payment-attempts'] = () => failure(409, 'QUOTE_EXPIRED');
  await open('/payments/retry');
  await click(byText('button', 'Try PayPal again'));
  expect(byText('button', 'Try PayPal again')).toBeNull();
  expect(byText('a', 'Get a new quote')).not.toBeNull();
});

it('requires confirmation, sends the PP booking ID, and distinguishes a request from return completion', async () => {
  const live = liveView();
  const path = '/api/v1/bookings/b-1/cancellation';
  routes['POST ' + path] = () => result({ bookingId: 'b-1', cancellationStatus: 'REQUESTED' }, 202);
  await open('/bookings/o-1');
  await click(byText('button', 'Request cancellation'));
  expect(calls('POST', path)).toHaveLength(0);
  await click(byText('button', 'Send cancellation request'));
  expect(new Headers(calls('POST', path)[0][1]?.headers).get('Idempotency-Key')).toBeTruthy();
  expect(text()).toContain('Cancellation request sent');
  expect(text()).toContain('ReservationApproved');
  expect(byText('button', 'Request cancellation')).toBeNull();
  routes['GET /api/v1/bookings/o-1'] = () => result({ ...order, reservationStatus: 'CANCELLED_BY_CUSTOMER',
    cancellationStatus: 'ACCEPTED', customerReturnStatus: 'PENDING' });
  await live.push();
  expect(text()).toContain('ReservationCancelled by customer');
  expect(text()).toContain('Return paymentPending');
  expect(text()).toContain('PaymentSucceeded');
});

it('reads a refusal without a push, stops polling and never replays the cancellation POST', async () => {
  liveView();
  const path = '/api/v1/bookings/b-1/cancellation';
  routes['POST ' + path] = () => result({ bookingId: 'b-1', cancellationStatus: 'REQUESTED' }, 202);
  await open('/bookings/o-1');
  await click(byText('button', 'Request cancellation'));
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
  try {
    routes['GET /api/v1/bookings/o-1'] = () => result({ ...order, cancellationStatus: 'REQUESTED' });
    await click(byText('button', 'Send cancellation request'));
    expect(text()).toContain('Cancellation request sent');
    routes['GET /api/v1/bookings/o-1'] = () => result({ ...order, cancellationStatus: 'REFUSED',
      refusalCode: 'BOOKING_NOT_CANCELLABLE' });
    await act(async () => { await vi.advanceTimersByTimeAsync(5000); });
    expect(text()).toContain('Cancellation declined');
    expect(text()).toContain('This reservation can no longer be cancelled.');
    expect(text()).not.toContain('Cancellation request sent');
    expect(text()).toContain('ReservationApproved');
    expect(text()).toContain('PaymentSucceeded');
    const reads = calls('GET', '/api/v1/bookings/o-1').length;
    await act(async () => { await vi.advanceTimersByTimeAsync(10000); });
    expect(calls('GET', '/api/v1/bookings/o-1')).toHaveLength(reads);
    expect(calls('POST', path)).toHaveLength(1);
  } finally {
    vi.useRealTimers();
  }
});

it.each([
  ['NOT_BOOKING_OWNER', 'could not verify that this reservation belongs to your account'],
  ['BOOKING_NOT_FOUND', 'could not find this reservation'],
  [null, 'Contact the property for details'],
])('explains a stored cancellation refusal on reload (%s)', async (refusalCode, message) => {
  liveView();
  routes['GET /api/v1/bookings/o-1'] = () => result({ ...order, cancellationStatus: 'REFUSED', refusalCode });
  await open('/bookings/o-1');
  expect(text()).toContain(message);
  expect(byText('button', 'Request cancellation')).toBeNull();
});

it('reuses the same attempt key after an ambiguous retry and rejects a non-PayPal URL', async () => {
  liveView();
  const redirect = vi.spyOn(checkoutRedirect, 'open').mockImplementation(() => {});
  expect(() => openPayPal('https://www.paypal.com.evil.invalid/')).toThrow();
  routes['GET /api/v1/payments/pay-1'] = () => result({ ...payment, status: 'FAILED', failureMessage: 'Card declined',
    expiresAt: inTenMinutes() });
  routes['GET /api/v1/bookings/o-1'] = () => result({ ...order, orderStatus: 'PAYMENT_PENDING', reservationStatus: null });
  const path = '/api/v1/bookings/o-1/payment-attempts';
  routes['POST ' + path] = () => failure(503, 'TEMPORARILY_UNAVAILABLE');
  await open('/payments/pay-1');
  expect(text()).toContain('Card declined');
  await click(byText('button', 'Try PayPal again'));
  expect(redirect).not.toHaveBeenCalled();
  routes['POST ' + path] = () => result({ orderId: 'o-1', paymentProvider: 'PAYPAL', expiresAt: inTenMinutes(),
    checkoutUrl: 'https://www.sandbox.paypal.com/checkoutnow?token=retry' }, 202);
  await click(byText('button', 'Try PayPal again'));
  const keys = calls('POST', path).map(([, init]) => new Headers(init?.headers).get('Idempotency-Key'));
  expect(keys[0]).toBeTruthy();
  expect(keys[0]).toBe(keys[1]);
  expect(redirect).toHaveBeenCalledOnce();
});

it('does not fetch an unknown payment or trust a success flag', async () => {
  await open('/payments/unknown?success=true');
  expect(text()).toContain('couldn’t identify your payment');
  expect(calls('GET', '/api/v1/payments/unknown')).toHaveLength(0);
});

it('formats the hold deadline in Indochina Time', () => {
  expect(holdTime('2026-12-01T07:38:00Z')).toBe('14:38 ICT');
});
