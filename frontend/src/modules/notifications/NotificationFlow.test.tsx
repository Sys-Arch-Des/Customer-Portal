// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { App } from '../../App';

// Stands in for the STOMP connection of the shared queue listener.
const queue = vi.hoisted(() => ({ connect: () => {}, message: (_body: string) => {}, stop: vi.fn(), started: 0 }));
vi.mock('../../shared/realtime/bookingQueue', () => ({
  listenToBookingQueue: ({ onConnect, onMessage }: { onConnect: () => void; onMessage: (body: string) => void }) => {
    Object.assign(queue, { connect: onConnect, message: onMessage, started: queue.started + 1 });
    return queue.stop;
  },
}));

const request = vi.fn<typeof fetch>();
let root: Root;
let routes: Record<string, () => Response | Promise<Response>>;

const result = (data: unknown, status = 200) => Response.json({ data }, { status });
const failure = (status: number) =>
  Response.json({ error: { code: 'E', message: 'E', retryable: status === 503 } }, { status });
const item = (id: string, overrides: object = {}) => ({ notificationId: id, type: 'BOOKING_CONFIRMED',
  sourceType: 'BOOKING', sourceId: 'pp-' + id, title: 'Booking confirmed', message: 'Stay ' + id + ' is confirmed.',
  isRead: false, createdAt: '2026-12-2' + id + 'T03:00:00Z', ...overrides });

const LIST = 'GET /api/v1/notifications?limit=20';
const bell = () => document.querySelector('.nt-bell');
const toast = () => document.querySelector<HTMLButtonElement>('.nt-toast');
const rows = () => [...document.querySelectorAll('.nt-list p')].map(node => node.textContent);
const text = () => document.querySelector('main')?.textContent ?? '';
const called = (key: string) => request.mock.calls.filter(([url, init]) => (init?.method ?? 'GET') + ' ' + url === key);

async function wait(ms = 0) {
  await act(async () => { await vi.advanceTimersByTimeAsync(ms); });
}

async function press(copy: string, within = 'main') {
  await act(async () => [...document.querySelectorAll<HTMLElement>(within + ' button, ' + within + ' a')]
    .find(node => node.textContent === copy)!.click());
  await wait();
}

const button = (copy: string) => [...document.querySelectorAll<HTMLButtonElement>('main button')]
  .find(node => node.textContent === copy);

// The whole toast is one button.
async function pressToast() {
  await act(async () => toast()!.click());
  await wait();
}

async function push(notification: object | string) {
  await act(async () => queue.message(typeof notification === 'string' ? notification : JSON.stringify(notification)));
  await wait();
}

async function open(path: string) {
  window.history.replaceState(null, '', path);
  await act(async () => root.render(<App />));
  await wait();
}

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
  queue.stop.mockReset();
  queue.started = 0;
  routes = {
    'POST /api/v1/auth/refresh': () => result({ accessToken: 'jwe',
      accessTokenExpiresAt: new Date(Date.now() + 900_000).toISOString() }),
    'GET /api/v1/customers/me': () => result({ customerId: 'c-1' }),
    'GET /api/v1/memberships/me': () => result({ customerId: 'c-1', membership: 'STANDARD', premiumUntil: null }),
    [LIST]: () => result({ items: [item('2'), item('1', { isRead: true })], nextCursor: null }),
    'GET /api/v1/bookings?limit=50': () => result({ items: [], nextCursor: null }),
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
});

it('shows a guest no bell and asks for nothing', async () => {
  sessionStorage.clear();
  await open('/search');
  expect(bell()).toBeNull();
  expect(request).not.toHaveBeenCalled();
  expect(queue.started).toBe(0);
});

it('counts unread notifications on the bell and marks one as read', async () => {
  routes['PATCH /api/v1/notifications/2/read'] = () => result(item('2', { isRead: true }));
  await open('/notifications');
  expect(bell()?.getAttribute('aria-label')).toBe('Notifications, 1 unread');
  expect(rows()).toEqual(['Stay 2 is confirmed.', 'Stay 1 is confirmed.']);
  await press('Mark as read');
  expect(bell()?.getAttribute('aria-label')).toBe('Notifications');
  expect(text()).not.toContain('Unread');
});

it('keeps a notification unread when the server did not save it', async () => {
  routes['PATCH /api/v1/notifications/2/read'] = () => failure(503);
  await open('/notifications');
  await press('Mark as read');
  expect(document.querySelector('[role=alert]')?.textContent).toContain('We couldn’t mark this notification as read');
  expect(bell()?.textContent).toBe('1');
});

it('shows a push as a toast for 8 seconds and keeps it in the inbox', async () => {
  await open('/notifications');
  await push(item('3', { title: 'Booking cancelled' }));
  expect(toast()?.textContent).toContain('Booking cancelled');
  expect(bell()?.textContent).toBe('2');
  await wait(7_900);
  expect(toast()).not.toBeNull();
  await wait(200);
  expect(toast()).toBeNull();
  expect(rows()[0]).toBe('Stay 3 is confirmed.');

  await push(item('3')); // the same notification again
  expect(rows()).toHaveLength(3);
});

it('opens the booking of a toast by its PP booking ID', async () => {
  routes['PATCH /api/v1/notifications/3/read'] = () => result(item('3', { isRead: true }));
  await open('/notifications');
  routes['GET /api/v1/bookings?limit=50'] = () => result({ items: [
    { orderId: 'o-8', bookingId: 'pp-8' }, { orderId: 'o-3', bookingId: 'pp-3' }], nextCursor: null });
  await push(item('3'));
  await pressToast();
  expect(window.location.pathname).toBe('/bookings/o-3');
  expect(toast()).toBeNull();
  expect(called('PATCH /api/v1/notifications/3/read')).toHaveLength(1);
});

// Holds every booking lookup, and answers them one at a time.
function holdLookups() {
  for (const id of ['2', '3', '4']) {
    routes['PATCH /api/v1/notifications/' + id + '/read'] = () => result(item(id, { isRead: true }));
  }
  const answers: ((response: Response) => void)[] = [];
  routes['GET /api/v1/bookings?limit=50'] = () => new Promise<Response>(resolve => { answers.push(resolve); });
  const items = ['2', '3', '4'].map(id => ({ orderId: 'o-' + id, bookingId: 'pp-' + id }));
  return async (lookup: number) => {
    await act(async () => answers[lookup](result({ items, nextCursor: null })));
    await wait();
  };
}

it('keeps a newer toast while the booking of an older one is still being looked up', async () => {
  const answer = holdLookups();
  await open('/notifications');
  await push(item('3'));
  await pressToast();
  await push(item('4'));
  await answer(0);
  expect(window.location.pathname).toBe('/bookings/o-3');
  expect(toast()?.textContent).toContain('Stay 4 is confirmed.');
  await wait(7_900);
  expect(toast()).not.toBeNull();
  await wait(200);
  expect(toast()).toBeNull();
});

const pressRow = (id: string) => async () => {
  const row = rows().indexOf('Stay ' + id + ' is confirmed.') + 1;
  await press('View booking', '.nt-list li:nth-child(' + row + ')');
};

it.each([
  ['toast, then a newer toast', pressToast, '3', pressToast, '4'],
  ['inbox, then toast', pressRow('2'), '2', pressToast, '4'],
  ['toast, then inbox', pressToast, '3', pressRow('2'), '2'],
])('opens the booking that was chosen last: %s', async (_, first, firstId, second, lastId) => {
  for (const order of [[0, 1], [1, 0]]) {
    const answer = holdLookups();
    await open('/notifications');
    if (firstId === '3') await push(item('3'));
    await first();
    await push(item('4'));
    await second();
    await answer(order[0]);
    if (order[0] === 0) expect(window.location.pathname).toBe('/notifications');
    await answer(order[1]);
    expect(window.location.pathname).toBe('/bookings/o-' + lastId);
    act(() => root.unmount());
    root = createRoot(document.body.appendChild(document.createElement('div')));
    sessionStorage.setItem('cp.refreshToken', 'refresh');
  }
});

it('shows one choice as loading in both the inbox and the toast', async () => {
  const answer = holdLookups();
  await open('/notifications');
  await push(item('3'));
  await pressRow('3')();
  expect(toast()?.disabled).toBe(true);
  await answer(0);
  expect(window.location.pathname).toBe('/bookings/o-3');
});

it('forgets a lookup when the customer leaves the page, also after coming back', async () => {
  const answer = holdLookups();
  await open('/notifications');
  await pressRow('2')();
  await press('Find a stay', 'header');
  await act(async () => document.querySelector<HTMLElement>('.nt-bell')!.click());
  await wait();
  expect(button('View booking')?.disabled).toBe(false);
  await answer(0);
  expect(window.location.pathname).toBe('/notifications');
});

it('shows three placeholder rows until the inbox is loaded', async () => {
  let answer!: (response: Response) => void;
  routes[LIST] = () => new Promise<Response>(resolve => { answer = resolve; });
  await open('/notifications');
  expect(document.querySelector('main [role=status]')?.textContent).toContain('Checking for new updates…');
  expect(document.querySelectorAll('.nt-loading li')).toHaveLength(3);
  await act(async () => answer(result({ items: [item('2')], nextCursor: null })));
  await wait();
  expect(document.querySelector('.nt-loading')).toBeNull();
  expect(text()).not.toContain('Checking for new updates…');
  expect(rows()).toHaveLength(1);
});

it('opens My bookings when the booking cannot be found', async () => {
  routes['PATCH /api/v1/notifications/2/read'] = () => result(item('2', { isRead: true }));
  await open('/notifications');
  await press('View booking');
  expect(window.location.pathname).toBe('/bookings');
});

it('reads the inbox again after a reconnect or an unreadable push', async () => {
  await open('/notifications');
  routes[LIST] = () => result({ items: [item('4'), item('2')], nextCursor: null });
  await act(async () => queue.connect());
  await wait();
  expect(rows()).toHaveLength(3);
  expect(toast()).toBeNull();
  const reads = called(LIST).length;
  await push('not json');
  expect(called(LIST)).toHaveLength(reads + 1);
});

// Notification `n` of a long inbox, a higher number is newer.
const nth = (n: number, isRead = false) => item('n' + n, { isRead, message: 'Stay ' + n,
  createdAt: new Date(Date.UTC(2026, 11, 1) + n * 60_000).toISOString() });
const range = (newest: number, oldest: number) =>
  Array.from({ length: newest - oldest + 1 }, (_, index) => 'Stay ' + (newest - index));

// Serves `all` like HTTP-14: 20 per page, and any item can be the cursor.
function serve(all: ReturnType<typeof nth>[]) {
  for (const key of Object.keys(routes)) if (key.startsWith(LIST)) delete routes[key];
  all.forEach((_, start) => {
    const page = all.slice(start, start + 20);
    const cursor = start ? '&cursor=' + all[start - 1].notificationId : '';
    const nextCursor = start + 20 < all.length ? page[19].notificationId : null;
    routes[LIST + cursor] = () => result({ items: page, nextCursor });
  });
}
const inbox = (newest: number, isRead = false) => Array.from({ length: newest }, (_, index) => nth(newest - index, isRead));

async function reconnect() {
  await act(async () => queue.connect());
  await wait();
}

it('shows 20 notifications at a time', async () => {
  serve(inbox(45));
  await open('/notifications');
  expect(rows()).toEqual(range(45, 26));
  await press('Show older');
  expect(rows()).toEqual(range(45, 6));
  await press('Show older');
  expect(rows()).toEqual(range(45, 1));
  expect(text()).not.toContain('Show older');
});

it('reaches every notification missed offline when the list was complete', async () => {
  serve(inbox(2));
  await open('/notifications');
  serve(inbox(23));
  await reconnect();
  expect(rows()).toEqual(range(23, 4));
  await press('Show older');
  expect(rows()).toEqual(range(23, 1));
  expect(text()).not.toContain('Show older');
});

it('reaches every notification missed offline when the list was partly loaded', async () => {
  serve(inbox(45));
  await open('/notifications');
  serve(inbox(90));
  await reconnect();
  for (let pressed = 0; pressed < 4; pressed += 1) await press('Show older');
  expect(rows()).toEqual(range(90, 1));
  expect(text()).not.toContain('Show older');
});

it('does not take a push during the reconnect for the end of the gap', async () => {
  serve(inbox(2));
  await open('/notifications');
  serve(inbox(44));
  const newest = routes[LIST];
  routes[LIST] = () => failure(503);
  await reconnect();
  await push(nth(44));
  routes[LIST] = newest;
  await reconnect();
  await press('Show older');
  await press('Show older');
  expect(rows()).toEqual(range(44, 1));
});

it('adds nothing when the gap could only be read in part, and reads it on retry', async () => {
  serve(inbox(2));
  await open('/notifications');
  serve(inbox(43));
  const second = LIST + '&cursor=n24';
  const answer = routes[second];
  routes[second] = () => failure(503);
  await reconnect();
  expect(rows()).toEqual(range(2, 1));
  expect(text()).toContain('Could not load notifications');
  routes[second] = answer;
  await press('Retry');
  expect(rows()).toEqual(range(43, 24));
  expect(document.querySelector('[role=alert]')).toBeNull();
});

it('counts unread notifications behind a read first page without showing more rows', async () => {
  const all = inbox(45, true);
  all[24] = { ...all[24], isRead: false };
  serve(all);
  await open('/notifications');
  expect(bell()?.getAttribute('aria-label')).toBe('Notifications, 1 unread');
  expect(rows()).toHaveLength(20);
});

it('drops an unread flag that another tab cleared below the first known notification', async () => {
  const all = inbox(20, true);
  all[19] = nth(1);
  serve(all);
  await open('/notifications');
  expect(bell()?.textContent).toBe('1');
  serve([nth(21), ...inbox(20, true)]);
  await reconnect();
  expect(bell()?.getAttribute('aria-label')).toBe('Notifications, 1 unread');
  await press('Show older');
  expect(rows()).toEqual(range(21, 1));
});

it('keeps a push and a local read that happen while a reconnect reads the inbox', async () => {
  const all = inbox(21, true);
  all[20] = nth(1);
  all[0] = nth(21);
  serve(all);
  await open('/notifications');
  expect(bell()?.textContent).toBe('2');
  let answer!: (response: Response) => void;
  const last = LIST + '&cursor=n2';
  routes[last] = () => new Promise<Response>(resolve => { answer = resolve; });
  await reconnect();
  await push(nth(22));
  routes['PATCH /api/v1/notifications/n21/read'] = () => result(nth(21, true));
  await press('Mark as read', '.nt-list li:nth-child(2)');
  await act(async () => answer(result({ items: [nth(1)], nextCursor: null })));
  await wait();
  expect(rows()[0]).toBe('Stay 22');
  expect(bell()?.textContent).toBe('2'); // n22 and n1, not n21
});

it('stops reading for the count at the 9+ cap', async () => {
  serve(inbox(45));
  await open('/search');
  expect(bell()?.textContent).toBe('9+');
  expect(request.mock.calls.filter(([url]) => String(url).includes('cursor='))).toHaveLength(0);
});

it('explains an outage and an empty inbox', async () => {
  routes[LIST] = () => failure(503);
  await open('/notifications');
  expect(text()).toContain('Could not load notifications');
  routes[LIST] = () => result({ items: [], nextCursor: null });
  await press('Retry');
  expect(text()).toContain('No notifications yet');
  expect([...document.querySelectorAll('main a')].find(node => node.textContent === 'View bookings')?.getAttribute('href'))
    .toBe('/bookings');
  expect(document.querySelector('[role=alert]')).toBeNull();
});

it('hides the bell and stays offline when the server refuses the account', async () => {
  routes[LIST] = () => failure(403);
  await open('/search');
  expect(bell()).toBeNull();
  expect(queue.started).toBe(0);
});

it('keeps one connection across pages and drops everything on sign-out', async () => {
  routes['POST /api/v1/auth/logout'] = () => new Response(null, { status: 204 });
  await open('/notifications');
  await push(item('3'));
  await press('Find a stay', 'header');
  expect(toast()).not.toBeNull();
  expect(queue.started).toBe(1);
  await press('Sign out', 'header');
  await press('Sign out', 'main');
  expect(queue.stop).toHaveBeenCalledOnce();
  expect(toast()).toBeNull();
  expect(bell()).toBeNull();
});

const suggestion = (overrides: object = {}) => item('4', { type: 'EVENT_SUGGESTIONS', sourceType: 'EVENT',
  sourceId: 'f-1', title: 'Places to stay for City Festival', message: 'Plain text from the server.',
  event: { name: 'City Festival', cityName: 'Ho Chi Minh City', venue: 'Nguyen Hue', startDate: '2027-03-20',
    endDate: '2027-03-21' },
  suggestedProviders: [
    { providerId: 'p-1', name: 'Example Hotel', category: 'HOTEL', logoUrl: 'https://example.com/p-1.webp',
      pricePerNight: { amount: 8500, currency: 'USD' }, overallRating: 4.6 },
    { providerId: 'p-2', name: 'Example Homestay', category: 'HOMESTAY', logoUrl: null,
      pricePerNight: { amount: 7000, currency: 'USD' }, overallRating: null }],
  searchLink: '/search?country=VN&city=hcmc', ...overrides });
const stays = () => [...document.querySelectorAll('.nt-stays li')];

it('shows the event, two providers and the city search of a stay suggestion', async () => {
  routes[LIST] = () => result({ items: [suggestion()], nextCursor: null });
  routes['PATCH /api/v1/notifications/4/read'] = () => result(suggestion({ isRead: true }));
  await open('/notifications');
  expect(text()).toContain('Places to stay for City Festival');
  expect(rows()[0]).toBe('20–21 Mar 2027 · Nguyen Hue, Ho Chi Minh City');
  expect(stays().map(node => node.querySelector('h4')?.textContent)).toEqual(['Example Hotel', 'Example Homestay']);
  expect(stays()[0].textContent).toContain('Hotel · 4.6 / 5');
  expect(stays()[0].textContent).toContain('US$85.00');
  expect(stays()[0].querySelector('img')?.getAttribute('src')).toBe('https://example.com/p-1.webp');
  expect(stays()[1].textContent).toContain('Homestay · No reviews yet');
  expect(stays()[1].querySelector('img')).toBeNull();
  expect(button('View booking')).toBeUndefined();
  await press('See all stays in Ho Chi Minh City');
  expect(window.location.pathname + window.location.search).toBe('/search?country=VN&city=hcmc');
  expect(called('PATCH /api/v1/notifications/4/read')).toHaveLength(1);
});

it('replaces a provider logo that does not load', async () => {
  routes[LIST] = () => result({ items: [suggestion()], nextCursor: null });
  await open('/notifications');
  await act(async () => { stays()[0].querySelector('img')!.dispatchEvent(new Event('error')); });
  expect(stays()[0].querySelector('img')).toBeNull();
  expect(stays()[0].querySelector('.nt-logo')?.textContent).toBe('E');
});

it('pushes a stay suggestion as a toast that opens the inbox', async () => {
  await open('/bookings');
  await push(suggestion({ suggestedProviders: [] }));
  expect(toast()?.textContent).toContain('20–21 Mar 2027 · Nguyen Hue, Ho Chi Minh City');
  await pressToast();
  expect(window.location.pathname).toBe('/notifications');
  expect(stays()).toHaveLength(0);
  expect(text()).toContain('No stays to suggest right now.');
  expect(text()).toContain('See all stays in Ho Chi Minh City');
});