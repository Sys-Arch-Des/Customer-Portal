// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { App } from '../../App';
import { clock } from './criteria';

// The display rate has its own tests (payments module); here it is fixed so the catalogue calls stay in order.
vi.mock('../payments/services/exchangeRateService', () => ({
  exchangeRate: () => Promise.resolve({ baseCurrency: 'USD', currency: 'VND', rate: 25400, source: 'FIXED', expiresAt: null }),
}));

const request = vi.fn<typeof fetch>();
let root: Root;
const query = 'country=VN&city=hcmc&checkIn=2027-01-18&checkOut=2027-01-20&adults=2';
const provider = {
  providerId: 'p-1', name: 'Pine House', city: 'hcmc', country: 'VN', category: 'HOTEL',
  overallRating: 4.8, roomTypes: ['DOUBLE_BED'], amenities: ['FREE_WIFI'],
  minPricePerNight: { amount: 8500, currency: 'USD' },
};
const room = {
  roomId: 'r-1', name: 'Garden room', roomType: 'DOUBLE_BED', providerId: 'p-1', capacity: 2,
  availableQuantity: 1, pricePerNight: { amount: 571500, currency: 'VND' }, amenities: ['KITCHEN'],
  branchAddress: '12 Garden Street', images: [],
};

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.spyOn(clock, 'today').mockReturnValue('2027-01-10'); // keeps the 18–20 Jan stays in the future
  vi.stubGlobal('fetch', request.mockReset());
  vi.stubGlobal('IntersectionObserver', undefined);
  root = createRoot(document.body.appendChild(document.createElement('div')));
});

afterEach(() => {
  act(() => root.unmount());
  document.body.replaceChildren();
  vi.unstubAllGlobals();
});

async function open(path: string) {
  window.history.replaceState(null, '', path);
  await act(async () => root.render(<App />));
}

const result = (data: unknown) => Response.json({ data });
const url = (n: number) => new URL(String(request.mock.calls[n][0]), 'https://test.invalid');
const click = async (selector: string) => act(async () => document.querySelector<HTMLElement>(selector)!.click());

it('searches as a guest and carries the stay to provider rooms and dated room details', async () => {
  request.mockResolvedValueOnce(result({ items: [provider], nextCursor: null }))
    .mockResolvedValueOnce(result({ provider, rooms: [room] }))
    .mockResolvedValueOnce(result(room));
  await open('/search?city=hcmc&country=VN');
  expect(request).not.toHaveBeenCalled();
  const field = (name: string) => document.querySelector<HTMLInputElement>('input[name="' + name + '"]')!;
  field('checkIn').value = '2027-01-18';
  field('checkOut').value = '2027-01-20';
  field('q').value = 'PiNE';
  for (const value of ['DOUBLE_BED', 'FREE_WIFI', 'KITCHEN', 'PETS_ALLOWED', 'AIR_CONDITIONING']) {
    await click('input[value="' + value + '"]');
  }
  await act(async () => document.querySelector('form')!.requestSubmit());
  expect(url(0).pathname).toBe('/api/v1/providers');
  expect(url(0).searchParams.get('q')).toBe('pine');
  expect(url(0).searchParams.getAll('roomTypes')).toEqual(['DOUBLE_BED']);
  expect(url(0).searchParams.getAll('amenities')).toHaveLength(4);
  expect(document.querySelector('.stay-price strong')?.textContent).toBe('From US$85.00 / night');
  expect(document.querySelector('.stay-price .money-converted')?.textContent).toBe('≈ 2,159,000 VND / night');
  expect(document.querySelector('.stay-price small')?.textContent).toContain('$170.00 total');
  expect(document.querySelector('[role=status]')?.textContent).toBe('No more results');
  await click('.stay-card');
  expect(url(1).pathname).toBe('/api/v1/providers/p-1/rooms');
  expect(url(1).search).toBe(url(0).search);
  expect(document.querySelector('.stay-room .stay-price strong')?.textContent).toContain('571,500 VND / night');
  expect(document.querySelector('.stay-room .stay-price small')?.textContent).toContain('1,143,000 VND total');
  expect(document.querySelector('.stay-room .money-converted')?.textContent).toBe('≈ US$22.50 / night');
  await click('.stay-room');
  expect(url(2).pathname + url(2).search).toBe('/api/v1/rooms/r-1?checkIn=2027-01-18&checkOut=2027-01-20');
  expect(document.body.textContent).toContain('12 Garden Street');
  expect(document.querySelector('aside .stay-price strong')?.textContent).toContain('1,143,000');
  expect(document.querySelector('aside .money-converted')?.textContent).toBe('≈ US$45.00');
  expect(document.querySelector('.stay-intro')?.textContent).toContain(provider.name);
  expect(request).toHaveBeenCalledTimes(3);
  expect(document.querySelector<HTMLAnchorElement>('.stay-back')?.pathname).toBe('/providers/p-1/rooms');
});

function observeMore() {
  let intersect!: () => void;
  vi.stubGlobal('IntersectionObserver', class {
    constructor(callback: (entries: { isIntersecting: boolean }[]) => void) {
      intersect = () => callback([{ isIntersecting: true }]);
    }
    observe() {}
    disconnect() {}
  });
  return () => intersect();
}

it('loads on intersection, preserves an opaque cursor and stops on a repeated cursor', async () => {
  const intersect = observeMore();
  const nextCursor = 'a+b/c==&d';
  request.mockResolvedValueOnce(result({ items: [provider], nextCursor }))
    .mockResolvedValueOnce(result({ items: [provider, { ...provider, providerId: 'p-2' }], nextCursor }));
  await open('/search?' + query);
  expect(request).toHaveBeenCalledTimes(1);
  expect(document.body.textContent).not.toContain('No more results');
  await act(async () => { intersect(); intersect(); });
  expect(request).toHaveBeenCalledTimes(2);
  expect(url(1).searchParams.get('cursor')).toBe(nextCursor);
  expect(document.querySelectorAll('.stay-card')).toHaveLength(2);
  expect(document.querySelector('.stay-more')).toBeNull();
});

it('keeps existing results on a timeout and retries the same cursor without IntersectionObserver', async () => {
  request.mockResolvedValueOnce(result({ items: [provider], nextCursor: 'two' }))
    .mockResolvedValueOnce(Response.json({ error: { code: 'SEARCH_TEMPORARILY_UNAVAILABLE' } }, { status: 503 }))
    .mockResolvedValueOnce(result({ items: [], nextCursor: null }));
  await open('/search?' + query);
  await click('.stay-more');
  expect(document.querySelector('[role=alert]')?.textContent).toContain('Search is temporarily unavailable');
  expect(document.body.textContent).not.toMatch(/No providers found|No more results/);
  await click('[role=alert] button');
  expect(url(2).search).toBe(url(1).search);
  expect(document.querySelectorAll('.stay-card')).toHaveLength(1);
  expect(document.querySelector('.stay-more')).toBeNull();
  expect(document.querySelector('[role=status]')?.textContent).toBe('No more results');
});

it('discards a late response after a new search and displays the current empty result', async () => {
  let finish!: (response: Response) => void;
  request.mockReturnValueOnce(new Promise<Response>(resolve => { finish = resolve; }))
    .mockResolvedValueOnce(result({ items: [], nextCursor: null }));
  await open('/search?' + query);
  await click('input[value="KITCHEN"]');
  await act(async () => document.querySelector('form')!.requestSubmit());
  expect(request.mock.calls[0][1]?.signal?.aborted).toBe(true);
  await act(async () => finish(result({ items: [provider], nextCursor: null })));
  expect(document.body.textContent).toContain('No providers found');
  expect(document.body.textContent).not.toContain('No more results');
  expect(document.querySelector('.stay-card')).toBeNull();
});

it('keeps a fresh search page free of date errors', async () => {
  await open('/search');
  expect(document.querySelector('form [role=alert]')).toBeNull();
});

it.each([
  ['checkIn=2027-01-09&checkOut=2027-01-11', 'Choose a check-in date from today onwards.'],
  ['checkIn=2027-01-10&checkOut=2027-02-10', 'A stay can be at most 30 nights.'],
])('explains a stale search link (%s) on load without searching', async (dates, message) => {
  await open('/search?country=VN&city=hcmc&' + dates + '&adults=2');
  expect(document.querySelector('form [role=alert]')?.textContent).toBe(message);
  expect(document.querySelector('.stay-results')).toBeNull();
  expect(request).not.toHaveBeenCalled();
});

it('reports zero availability on a dates-only link without an invalid provider lookup', async () => {
  request.mockResolvedValueOnce(result({ ...room, availableQuantity: 0 }));
  await open('/rooms/r-1?checkIn=2027-01-18&checkOut=2027-01-20');
  expect(document.body.textContent).toContain('Unavailable for your dates');
  expect(document.querySelector('.stay-price')).toBeNull();
  expect(request).toHaveBeenCalledTimes(1);
});

it('loads the provider name on a shared room link with search criteria', async () => {
  request.mockResolvedValueOnce(result(room)).mockResolvedValueOnce(result({ provider, rooms: [] }));
  await open('/rooms/r-1?' + query);
  expect(url(1).pathname).toBe('/api/v1/providers/p-1/rooms');
  expect(url(1).searchParams.get('city')).toBe('hcmc');
  expect(document.querySelector('.stay-intro')?.textContent).toContain(provider.name);
  expect(document.querySelector('aside h2')?.textContent).toBe(provider.name);
});

it('keeps the room and address visible if provider lookup fails', async () => {
  request.mockResolvedValueOnce(result(room)).mockRejectedValueOnce(new TypeError('Network error'));
  await open('/rooms/r-1?' + query);
  expect(request).toHaveBeenCalledTimes(2);
  expect(document.querySelector('h1')?.textContent).toBe(room.name);
  expect(document.body.textContent).toContain(room.branchAddress);
  expect(document.body.textContent).toContain('Provider p-1');
});

it.each([
  { stock: 1, capacity: 2, adults: 2, fits: false },
  { stock: 2, capacity: 1, adults: 3, fits: false },
  { stock: 2, capacity: 2, adults: 4, fits: true },
])('uses the same stock and capacity rules on both screens %j', async ({ stock, capacity, adults, fits }) => {
  const listing = { ...room, availableQuantity: stock, capacity, pricePerNight: provider.minPricePerNight };
  request.mockResolvedValueOnce(result({ provider, rooms: [listing] })).mockResolvedValueOnce(result(listing));
  const params = new URLSearchParams(query);
  params.set('adults', String(adults));
  params.set('rooms', '2');
  await open('/providers/p-1/rooms?' + params);
  expect(document.querySelector('.stay-room')?.textContent?.includes('Unavailable for your dates')).toBe(!fits);
  expect(document.querySelector('.stay-room')?.textContent?.includes('$340.00 total')).toBe(fits);
  if (fits) expect(document.querySelector('.stay-price strong')?.textContent).toBe('US$85.00 / night');
  await click('.stay-room');
  expect(document.body.textContent?.includes('Unavailable for your dates')).toBe(!fits);
  expect(document.body.textContent?.includes('$340.00')).toBe(fits);
});

it('shows the catalogue summary and paged public reviews without owner actions', async () => {
  const guest = { reviewId: 'a', customerName: 'Guest', overall: 4, comment: 'Lovely', createdAt: '2026-01-14' };
  request.mockResolvedValueOnce(result({ provider, rooms: [room] }))
    .mockResolvedValueOnce(result({ items: [guest], nextCursor: 'second' }))
    .mockResolvedValueOnce(result({ items: [{ ...guest, reviewId: 'b', comment: 'Comfy' }], nextCursor: null }));
  await open('/providers/p-1/rooms?' + query);
  const summary = document.querySelector('[data-variant="summary"]')!;
  expect(summary.getAttribute('aria-label')).toBe('4.8 out of 5 stars');
  expect(Number((summary.lastElementChild as HTMLElement).style.getPropertyValue('--fill'))).toBeCloseTo(0.8);
  await click('a[href*="/reviews?"]');
  expect(url(1).pathname).toBe('/api/v1/providers/p-1/reviews');
  expect(document.body.textContent).toContain('Lovely');
  await click('.reviews > button');
  expect(url(2).searchParams.get('cursor')).toBe('second');
  expect(document.querySelectorAll('.review-card')).toHaveLength(2);
  expect(document.body.textContent).toContain('Comfy');
  expect(document.querySelector('.review-card__actions')).toBeNull();
  expect(document.querySelector('.reviews [role="radio"]')).toBeNull();
});

const partner = {
  room: { platformId: 'fixture-pp', entityId: 'room-101' },
  providerName: 'Garden Hotel', roomName: 'Garden Double', cityName: 'Da Nang', country: 'VN',
  capacity: 2, availableQuantity: 3, priceHintPerNight: { amount: 6000, currency: 'USD' },
  roomType: 'DOUBLE_BED', images: [], amenities: ['FREE_WIFI'], propertyTimeZone: 'Asia/Ho_Chi_Minh',
};

it('opens scoped partner details, shows rules and never uses the local booking or provider path', async () => {
  request.mockResolvedValueOnce(result({ items: [provider], partnerRooms: [partner], nextCursor: null }))
    .mockResolvedValueOnce(result({ ...partner, address: { line: 'River Street', district: 'West' },
      sizeSqm: 32, description: 'River view', checkInTime: '14:00', checkOutTime: '12:00',
      bookingRules: { minNights: 2, maxNights: 5, minLeadTimeHours: 0, maxLeadTimeDays: 60, maxQuantity: 2 } }));
  await open('/search?' + query.replace('hcmc', 'da-nang') + '&children=1&rooms=2');
  expect(document.querySelectorAll('.stay-card')).toHaveLength(2);
  expect(document.querySelector('.stay-partner')?.textContent).toContain('$60.00 / night');
  await click('.stay-partner');
  expect(url(1).pathname).toBe('/api/v1/rooms/room-101');
  expect(Object.fromEntries(url(1).searchParams)).toMatchObject({
    platformId: 'fixture-pp', children: '1', adults: '2', rooms: '2', checkIn: '2027-01-18', checkOut: '2027-01-20',
  });
  for (const field of ['River view', '32 m²', 'River Street, West', 'Check-in 14:00', 'Check-out 12:00',
    'Minimum nights · 2', 'Maximum nights · 5', 'Minimum advance notice (hours) · 0',
    'Maximum advance booking (days) · 60', 'Maximum rooms · 2', '$240.00']) {
    expect(document.body.textContent).toContain(field);
  }
  expect(document.querySelector('a[href*="/book?"]')).toBeNull();
  expect(document.querySelector<HTMLAnchorElement>('.stay-back')?.pathname).toBe('/search');
  expect(request).toHaveBeenCalledTimes(2);
});

it('keeps PP results and explains the outage when partner search fails', async () => {
  request.mockResolvedValueOnce(result({ items: [provider], partnersUnavailable: true }));
  await open('/search?' + query);
  expect(document.body.textContent).toContain('Some partner rooms are temporarily unavailable');
  expect(document.body.textContent).toContain(provider.name);
  expect(document.body.textContent).not.toContain('No more results');
});

it('does not report a complete empty search when PMS is unavailable', async () => {
  request.mockResolvedValueOnce(result({ items: [], partnersUnavailable: true }));
  await open('/search?' + query.replace('hcmc', 'da-nang'));
  expect(document.body.textContent).toContain('Some partner rooms are temporarily unavailable');
  expect(document.body.textContent).not.toContain('No providers found');
});

it('loads a PMS-only continuation automatically after an empty filtered page', async () => {
  const intersect = observeMore();
  request.mockResolvedValueOnce(result({ items: [], partnerRooms: [], partnerNextCursor: 'page/2' }))
    .mockResolvedValueOnce(result({ items: [], partnerRooms: [partner], partnerNextCursor: 'page/2' }));
  await open('/search?' + query.replace('hcmc', 'da-nang'));
  await act(async () => { intersect(); intersect(); });
  expect(request).toHaveBeenCalledTimes(2);
  expect(url(1).searchParams.get('partnerCursor')).toBe('page/2');
  expect(url(1).searchParams.has('cursor')).toBe(false);
  expect(document.querySelector('.stay-partner')?.textContent).toContain('Garden Hotel');
  expect(document.querySelector('.stay-more')).toBeNull();
});

it('advances only the remaining cursor and deduplicates by platform and room together', async () => {
  request.mockResolvedValueOnce(result({ items: [provider], partnerRooms: [partner], partnerNextCursor: 'opaque+/=' }))
    .mockResolvedValueOnce(result({ items: [], partnerRooms: [partner,
      { ...partner, room: { ...partner.room, platformId: 'other-pp' } }] }));
  await open('/search?' + query);
  await click('.stay-more');
  expect(url(1).searchParams.get('partnerCursor')).toBe('opaque+/=');
  expect(url(1).searchParams.has('cursor')).toBe(false);
  expect(document.querySelectorAll('.stay-partner')).toHaveLength(2);
  expect(document.querySelector('.stay-more')).toBeNull();
});
