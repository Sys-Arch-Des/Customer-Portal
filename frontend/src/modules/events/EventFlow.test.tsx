// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { App } from '../../App';

const request = vi.fn<typeof fetch>();
let root: Root;
let routes: Record<string, () => Response | Promise<Response>>;

const result = (data: unknown, status = 200) => Response.json({ data }, { status });
const failure = (status: number, code: string, message = code, fieldErrors?: { field: string; message: string }[]) =>
  Response.json({ error: { code, message, retryable: status === 503, fieldErrors } }, { status });
const none = () => new Response(null, { status: 204 });

const temple = { eventId: 'e-1', name: 'Hung Kings’ Temple Festival', description: 'Offerings and a procession.',
  city: 'viet-tri', cityName: 'Viet Tri', province: 'Phu Tho', country: 'VN', venue: 'Hung Temple',
  startDate: '2027-04-12', endDate: '2027-04-14', isFavourite: false };
const lanterns = { ...temple, eventId: 'e-2', name: 'Winter Lantern Festival', city: 'chicago', cityName: 'Chicago',
  province: 'Illinois', country: 'US', venue: 'Grant Park', startDate: '2027-01-30', endDate: '2027-02-02',
  isFavourite: true };
const admin = { ...temple, endsAt: '2099-04-14T16:59:59Z', favouriteCount: 2 };
const cities = [{ code: 'hcmc', name: 'Ho Chi Minh City', country: 'VN' },
  { code: 'viet-tri', name: 'Viet Tri', country: 'VN' }, { code: 'chicago', name: 'Chicago', country: 'US' }];

const calls = (method: string) => request.mock.calls.filter(([, init]) => init?.method === method)
  .map(([url, init]) => [url, init?.body ? JSON.parse(String(init.body)) : undefined])
  .filter(([url]) => String(url).includes('/events'));
const title = () => document.querySelector('h1')?.textContent;
const text = () => document.querySelector('main')?.textContent ?? '';
const rows = () => [...document.querySelectorAll('.ev-list h3')].map(node => node.textContent);
const alert = () => document.querySelector('[role=alert]')?.textContent;

async function wait() {
  await act(async () => { await vi.advanceTimersByTimeAsync(0); });
}

async function press(copy: string) {
  await act(async () => [...document.querySelectorAll<HTMLElement>('main a, main button')]
    .find(node => node.textContent === copy)!.click());
  await wait();
}

async function fill(id: string, value: string) {
  const field = document.getElementById(id) as HTMLInputElement;
  await act(async () => {
    Object.getOwnPropertyDescriptor(Object.getPrototypeOf(field), 'value')!.set!.call(field, value);
    field.dispatchEvent(new Event(field.tagName === 'SELECT' ? 'change' : 'input', { bubbles: true }));
  });
}

async function open(path: string) {
  window.history.replaceState(null, '', path);
  await act(async () => root.render(<App />));
  await wait();
}

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
  routes = {
    'POST /api/v1/auth/refresh': () => result({ accessToken: 'jwe',
      accessTokenExpiresAt: new Date(Date.now() + 900_000).toISOString() }),
    'GET /api/v1/customers/me': () => result({ customerId: 'c-1' }),
    'GET /api/v1/memberships/me': () => result({ customerId: 'c-1', membership: 'STANDARD', premiumUntil: null }),
    'GET /api/v1/events': () => result({ items: [lanterns, temple] }),
    'GET /api/v1/events/e-1': () => result(temple),
    'GET /api/v1/admin/events': () => result({ items: [admin] }),
    'GET /api/v1/admin/events/cities': () => result({ items: cities }),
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

it('sends a guest to sign in without asking for events', async () => {
  sessionStorage.clear();
  await open('/events');
  expect(document.querySelector('input[name=identifier]')).not.toBeNull();
  expect(request).not.toHaveBeenCalled();
});

it('shows only the Premium offer to a Standard or expired customer', async () => {
  for (const path of ['/events', '/events/favourites', '/events/e-1']) {
    routes['GET /api/v1' + (path.endsWith('e-1') ? path : '/events')] = () => failure(403, 'PREMIUM_REQUIRED');
    await open(path);
    expect(title()).toBe('Explore regional events with Premium');
    expect(text()).not.toContain('Festival');
    act(() => root.unmount());
    root = createRoot(document.body.appendChild(document.createElement('div')));
    sessionStorage.setItem('cp.refreshToken', 'refresh');
  }
});

it('lists events, marks favourites and filters by country, city and month', async () => {
  await open('/events');
  expect(title()).toBe('Regional events');
  expect(document.querySelector('header nav [aria-current]')?.textContent).toBe('Events');
  expect(rows()).toEqual(['Winter Lantern Festival', 'Hung Kings’ Temple Festival']);
  expect(text()).toContain('14 Apr 2027 · Viet Tri, Vietnam');
  expect(document.querySelectorAll('.ev-status')).toHaveLength(1);

  await fill('event-country', 'VN');
  expect([...document.querySelectorAll('#event-city option')].map(node => node.textContent))
    .toEqual(['Any city', 'Viet Tri']);
  await press('Apply filters');
  expect(rows()).toEqual(['Hung Kings’ Temple Festival']);

  await fill('event-month', '2027-02');
  await press('Apply filters');
  expect(text()).toContain('No matching events');
  await press('Change filters');
  expect(rows()).toHaveLength(2);
});

it('saves and removes a favourite on the event page', async () => {
  routes['POST /api/v1/events/e-1/favourite'] = () =>
    result({ favoriteId: 'f-1', eventId: 'e-1', isFavourite: true }, 202);
  routes['DELETE /api/v1/events/e-1/favourite'] = none;
  await open('/events/e-1');
  expect(title()).toBe('Hung Kings’ Temple Festival');
  expect(text()).toContain('Hung Temple');
  expect(text()).toContain('Viet Tri, Phu Tho, Vietnam');

  await press('Save favourite');
  expect(text()).toContain('Saved to favourites');
  const stays = [...document.querySelectorAll('a')].find(node => node.textContent === 'Find nearby stays');
  expect(stays?.getAttribute('href')).toBe('/search?country=VN&city=viet-tri');
  await press('Remove favourite');
  expect(text()).toContain('Save this event');
  expect(calls('POST').slice(-1)[0][0]).toBe('/api/v1/events/e-1/favourite');
  expect(calls('DELETE')).toHaveLength(1);
});

it('keeps the event after a failed save and shows the Premium offer when Premium has ended', async () => {
  routes['POST /api/v1/events/e-1/favourite'] = () => failure(503, 'SERVICE_UNAVAILABLE');
  await open('/events/e-1');
  await press('Save favourite');
  expect(alert()).toContain('We couldn’t update your favourites');
  routes['POST /api/v1/events/e-1/favourite'] = () => failure(409, 'EVENT_ENDED', 'This event has already ended.');
  await press('Save favourite');
  expect(alert()).toBe('This event has already ended.');
  expect(text()).toContain('Save this event');

  routes['POST /api/v1/events/e-1/favourite'] = () => failure(403, 'PREMIUM_REQUIRED');
  await press('Save favourite');
  expect(title()).toBe('Explore regional events with Premium');
});

it('shows only saved events under Favourites and can remove them', async () => {
  routes['DELETE /api/v1/events/e-2/favourite'] = none;
  await open('/events/favourites');
  expect(rows()).toEqual(['Winter Lantern Festival']);
  await press('Remove favourite');
  expect(text()).toContain('No saved events');
});

it('explains a missing event and recovers from an outage', async () => {
  routes['GET /api/v1/events/e-9'] = () => failure(404, 'EVENT_NOT_FOUND');
  await open('/events/e-9');
  expect(alert()).toContain('We couldn’t find this event');

  routes['GET /api/v1/events'] = () => failure(503, 'SERVICE_UNAVAILABLE');
  await press('Back to events');
  expect(alert()).toContain('Could not load events.');
  routes['GET /api/v1/events'] = () => result({ items: [] });
  await press('Try again');
  expect(text()).toContain('There are no upcoming events right now.');
});

it('keeps customers out of the admin pages', async () => {
  routes['GET /api/v1/admin/events'] = () => failure(403, 'FORBIDDEN');
  routes['GET /api/v1/admin/events/cities'] = () => failure(403, 'FORBIDDEN');
  await open('/admin/events');
  expect(title()).toBe('Event management is restricted');
  expect(request.mock.calls.some(([url]) => String(url).includes('memberships'))).toBe(false);
});

it('reports missing fields, then publishes an event with its location', async () => {
  await open('/admin/events/new');
  await press('Publish event');
  expect([...document.querySelectorAll('.bk-field-error')]).toHaveLength(6);
  expect(document.activeElement?.id).toBe('event-name');
  expect(calls('POST')).toHaveLength(0);

  await fill('event-name', 'F');
  expect(document.activeElement?.id).toBe('event-name');
  await fill('event-name', 'Fireworks');
  expect(document.activeElement?.id).toBe('event-name');
  await fill('event-country', 'US');
  await fill('event-city', 'chicago');
  await fill('event-venue', 'Grant Park');
  await fill('event-description', 'By the lake');
  await fill('event-startDate', '2027-07-04');
  await fill('event-endDate', '2027-07-03');
  await press('Publish event');
  expect(text()).toContain('End date must not be before start date.');
  await fill('event-endDate', '2027-07-04');

  routes['POST /api/v1/admin/events'] = () => failure(400, 'VALIDATION_ERROR', 'Check', [
    { field: 'name', message: 'Use at most 150 characters.' }]);
  await press('Publish event');
  expect(document.getElementById('event-name-error')?.textContent).toBe('Use at most 150 characters.');
  await fill('event-name', 'Lake fireworks');
  routes['POST /api/v1/admin/events'] = () => result(admin, 201);
  await press('Publish event');

  expect(calls('POST').slice(-1)[0]).toEqual(['/api/v1/admin/events', { name: 'Lake fireworks',
    description: 'By the lake', city: 'chicago', province: '', venue: 'Grant Park', startDate: '2027-07-04', endDate: '2027-07-04' }]);
  expect(window.location.pathname).toBe('/admin/events');
});

it('keeps the focus while an admin types after a validation error', async () => {
  await open('/admin/events/new');
  await press('Publish event');
  expect(document.activeElement?.id).toBe('event-name');

  await fill('event-name', 'D');
  expect(document.activeElement?.id).toBe('event-name');
  await fill('event-name', 'Da Nang Coastal Walk');
  expect(document.activeElement?.id).toBe('event-name');

  document.getElementById('event-venue')!.focus();
  await fill('event-venue', 'M');
  expect(document.activeElement?.id).toBe('event-venue');

  await press('Publish event');
  expect(document.activeElement?.id).toBe('event-city');
});

it('moves to the field the server rejected, then keeps the focus while the admin types', async () => {
  routes['PATCH /api/v1/admin/events/e-1'] = () => failure(400, 'VALIDATION_ERROR', 'Check', [
    { field: 'name', message: 'Check the name.' }, { field: 'venue', message: 'Check the address.' }]);
  await open('/admin/events/e-1/edit');
  await fill('event-name', 'New name');
  await press('Save changes');
  expect(document.activeElement?.id).toBe('event-name');
  await fill('event-name', 'New name 2');
  expect(document.activeElement?.id).toBe('event-name');
});

it('edits an event from its saved details', async () => {
  routes['PATCH /api/v1/admin/events/e-1'] = () => result(admin);
  await open('/admin/events');
  expect(text()).toContain('Published · 2 favourites');
  await press('Edit event');
  expect((document.getElementById('event-city') as HTMLSelectElement).value).toBe('viet-tri');
  await fill('event-description', 'New text');
  await press('Save changes');
  expect(calls('PATCH')[0][1]).toEqual({ description: 'New text' });
  expect(title()).toBe('Manage regional events');
});

it('deletes an event only after confirmation', async () => {
  routes['DELETE /api/v1/admin/events/e-1'] = () => failure(503, 'SERVICE_UNAVAILABLE');
  await open('/admin/events');
  const confirm = async (copy: string) => {
    await act(async () => [...document.querySelectorAll<HTMLElement>('dialog button')]
      .find(node => node.textContent === copy)!.click());
    await wait();
  };
  await press('Delete event');
  expect(document.querySelector('dialog')?.textContent).toContain('It is saved by 2 customers.');
  await confirm('Keep event');
  expect(calls('DELETE')).toHaveLength(0);

  await press('Delete event');
  await confirm('Delete event');
  expect(alert()).toContain('We couldn’t delete this event');
  expect(rows()).toHaveLength(1);

  routes['DELETE /api/v1/admin/events/e-1'] = none;
  await press('Delete event');
  await confirm('Delete event');
  expect(title()).toBe('Event deleted');
  await press('Back to events');
  expect(text()).toContain('No events yet');
});

// A response that arrives only when the test says so.
function later() {
  let send!: (response: Response) => void;
  const response = new Promise<Response>(resolve => { send = resolve; });
  return {
    route: () => response,
    send: async (answer: Response) => {
      await act(async () => send(answer));
      await wait();
    },
  };
}

const button = (copy: string) => [...document.querySelectorAll<HTMLButtonElement>('main a, main button')]
  .find(node => node.textContent === copy);

it('sends only the edited fields, so a newer edit by another admin stays', async () => {
  let saved = { ...admin };
  routes['GET /api/v1/admin/events'] = () => result({ items: [saved] });
  routes['PATCH /api/v1/admin/events/e-1'] = () => {
    saved = { ...saved, ...calls('PATCH').slice(-1)[0][1] as object };
    return result(saved);
  };
  await open('/admin/events/e-1/edit');
  saved = { ...saved, venue: 'New venue' }; // the other admin
  await fill('event-description', 'New text');
  await fill('event-province', '');
  await press('Save changes');
  expect(calls('PATCH')[0][1]).toEqual({ description: 'New text', province: '' });
  expect(saved.venue).toBe('New venue');
});

it('sends nothing when no field was edited', async () => {
  await open('/admin/events/e-1/edit');
  await press('Save changes');
  expect(calls('PATCH')).toHaveLength(0);
  expect(title()).toBe('Manage regional events');
});

it('cannot keep an event while it is being deleted, and can retry after a failure', async () => {
  const first = later();
  routes['DELETE /api/v1/admin/events/e-1'] = first.route;
  await open('/admin/events');
  const inDialog = (copy: string) => [...document.querySelectorAll<HTMLElement>('dialog button')]
    .find(node => node.textContent === copy);
  await press('Delete event');
  await act(async () => inDialog('Delete event')!.click());
  expect(inDialog('Keep event')).toBeUndefined();
  await first.send(failure(503, 'SERVICE_UNAVAILABLE'));
  expect(alert()).toContain('We couldn’t delete this event');
  expect(rows()).toHaveLength(1);

  const second = later();
  routes['DELETE /api/v1/admin/events/e-1'] = second.route;
  await press('Delete event');
  expect(inDialog('Keep event')).toBeDefined();
  await act(async () => inDialog('Delete event')!.click());
  expect(inDialog('Keep event')).toBeUndefined();
  await second.send(none());
  expect(title()).toBe('Event deleted');
});

it.each([
  ['/admin/events/e-1/edit', 'PATCH /api/v1/admin/events/e-1', 'Save changes'],
  ['/admin/events/new', 'POST /api/v1/admin/events', 'Publish event'],
])('hides Cancel while %s is saving and then loads the new list', async (path, route, submit) => {
  let name = admin.name;
  routes['GET /api/v1/admin/events'] = () => result({ items: [{ ...admin, name }] });
  const first = later();
  routes[route] = first.route;
  await open(path);
  await fill('event-name', 'New name');
  await fill('event-city', 'hcmc');
  await fill('event-venue', 'City park');
  await fill('event-description', 'By the river');
  await fill('event-startDate', '2027-04-12');
  await fill('event-endDate', '2027-04-14');
  await press(submit);
  expect(button('Cancel')).toBeUndefined();
  await first.send(failure(503, 'SERVICE_UNAVAILABLE'));
  expect(button('Cancel')).toBeDefined();

  const second = later();
  routes[route] = second.route;
  await press(submit);
  expect(window.location.pathname).toBe(path);
  name = 'New name';
  await second.send(result(admin));
  expect(rows()).toEqual(['New name']);
});

it('reloads the list when the save finishes after the admin left through the menu', async () => {
  let name = admin.name;
  routes['GET /api/v1/admin/events'] = () => result({ items: [{ ...admin, name }] });
  const patch = later();
  routes['PATCH /api/v1/admin/events/e-1'] = patch.route;
  await open('/admin/events/e-1/edit');
  await fill('event-name', 'New name');
  await press('Save changes');
  await act(async () => document.querySelector<HTMLElement>('header nav a[href="/admin/events"]')!.click());
  await wait();
  expect(rows()).toEqual([admin.name]);
  name = 'New name';
  await patch.send(result(admin));
  expect(rows()).toEqual(['New name']);
});

it('keeps a new draft open when an earlier save finishes late', async () => {
  const patch = later();
  routes['PATCH /api/v1/admin/events/e-1'] = patch.route;
  await open('/admin/events/e-1/edit');
  await fill('event-name', 'New name');
  await press('Save changes');
  await act(async () => document.querySelector<HTMLElement>('header nav a[href="/admin/events"]')!.click());
  await wait();
  await press('Create event');
  await fill('event-name', 'Next event');
  await patch.send(result(admin));
  expect(window.location.pathname).toBe('/admin/events/new');
  expect((document.getElementById('event-name') as HTMLInputElement).value).toBe('Next event');
});

it('disables every Remove favourite button while one is being removed', async () => {
  routes['GET /api/v1/events'] = () => result({ items: [lanterns, { ...temple, isFavourite: true }] });
  const removal = later();
  routes['DELETE /api/v1/events/e-2/favourite'] = removal.route;
  await open('/events/favourites');
  const buttons = () => [...document.querySelectorAll<HTMLButtonElement>('.ev-list button')];
  await press('Remove favourite');
  expect(buttons().map(node => node.disabled)).toEqual([true, true]);
  await removal.send(none());
  expect(rows()).toEqual(['Hung Kings’ Temple Festival']);
  expect(buttons()[0].disabled).toBe(false);
});


it('opens event management after an admin signs in', async () => {
  sessionStorage.clear();
  routes['POST /api/v1/auth/login'] = () => result({ customer: { customerId: 'a-1', email: 'a@b.test', role: 'ADMIN' },
    accessToken: 'jwe', accessTokenExpiresAt: new Date(Date.now() + 900_000).toISOString(), refreshToken: 'r' });
  await open('/login');
  const form = document.querySelector('form')!;
  (form.querySelector('[name=identifier]') as HTMLInputElement).value = 'admin@roomscanner.test';
  (form.querySelector('[name=password]') as HTMLInputElement).value = 'fixture';
  await act(async () => { form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })); });
  await wait();
  expect(window.location.pathname).toBe('/admin/events');
  expect(title()).toBe('Manage regional events');
});
