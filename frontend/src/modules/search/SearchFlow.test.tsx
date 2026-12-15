// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { App } from '../../App';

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
  expect(document.body.textContent).toContain('$170.00');
  await click('.stay-card');
  expect(url(1).pathname).toBe('/api/v1/providers/p-1/rooms');
  expect(url(1).search).toBe(url(0).search);
  await click('.stay-room');
  expect(url(2).pathname + url(2).search).toBe('/api/v1/rooms/r-1?checkIn=2027-01-18&checkOut=2027-01-20');
  expect(document.body.textContent).toContain('12 Garden Street');
  expect(document.body.textContent).toContain('1,143,000');
  expect(document.querySelector<HTMLAnchorElement>('.stay-back')?.pathname).toBe('/providers/p-1/rooms');
});

it('loads on intersection, preserves an opaque cursor and stops on a repeated cursor', async () => {
  let intersect!: () => void;
  vi.stubGlobal('IntersectionObserver', class {
    constructor(callback: (entries: { isIntersecting: boolean }[]) => void) {
      intersect = () => callback([{ isIntersecting: true }]);
    }
    observe() {}
    disconnect() {}
  });
  const nextCursor = 'a+b/c==&d';
  request.mockResolvedValueOnce(result({ items: [provider], nextCursor }))
    .mockResolvedValueOnce(result({ items: [provider, { ...provider, providerId: 'p-2' }], nextCursor }));
  await open('/search?' + query);
  expect(request).toHaveBeenCalledTimes(1);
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
  expect(document.querySelector('[role=alert]')).not.toBeNull();
  expect(document.body.textContent).not.toContain('No stays found');
  await click('[role=alert] button');
  expect(url(2).search).toBe(url(1).search);
  expect(document.querySelectorAll('.stay-card')).toHaveLength(1);
  expect(document.querySelector('.stay-more')).toBeNull();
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
  expect(document.body.textContent).toContain('No stays found');
  expect(document.querySelector('.stay-card')).toBeNull();
});

it('reports zero availability on a room deep link', async () => {
  request.mockResolvedValueOnce(result({ ...room, availableQuantity: 0 }));
  await open('/rooms/r-1?' + query);
  expect(document.body.textContent).toContain('Unavailable for your dates');
  expect(document.querySelector('.stay-price')).toBeNull();
});
