// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { MyReviewsList } from './MyReviewsList';
import { WriteReview } from './ReviewPages';

const request = vi.fn<typeof fetch>();
let root: Root;
const stay = {
  bookingId: 'b1', platformId: 'platform-14', providerId: 'p1', providerName: 'Pine House',
  checkIn: '2025-01-01', checkOut: '2025-01-02', group: 'NOT_REVIEWED', reservationStatus: 'COMPLETED',
  reviewEligibilityStatus: 'ELIGIBLE', reviewEligibleFrom: '2025-01-01T00:00:00Z',
};
const response = (data: unknown) => Response.json({ data });
const page = (items: unknown[], nextCursor: string | null = null) => response({ items, nextCursor });
const presets = () => response({ category: 'ROOM', starGroup: '4-5',
  options: ['Quiet', 'Clean', 'Spacious'].map(label => ({ optionId: label.toLowerCase(), label })) });
const published = {
  reviewId: 'r1', providerId: 'p1', providerName: 'Pine House', createdAt: '2025-01-02',
  overall: 4, comment: 'A relaxing stay.',
  categoryRatings: [{ category: 'ROOM', score: 5, selectedOptionIds: ['quiet'] }],
};

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.stubGlobal('fetch', request.mockReset());
  root = createRoot(document.body.appendChild(document.createElement('div')));
});

afterEach(() => {
  act(() => root.unmount());
  document.body.replaceChildren();
  vi.unstubAllGlobals();
});

async function open(path = '/reviews/new') {
  await act(async () => root.render(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route path="/reviews/new" element={<WriteReview />} />
        <Route path="/reviews/me" element={<MyReviewsList />} />
      </Routes>
    </MemoryRouter>
  ));
}

const button = (name: string) => Array.from(document.querySelectorAll('button')).find(b => b.textContent === name)!;
const click = (name: string) => act(async () => button(name).click());
function star(label: string, n: number) {
  return document.querySelectorAll<HTMLButtonElement>('[role="radiogroup"][aria-label="' + label + '"] button')[n - 1];
}
const rate = (label: string, n: number) => act(async () => star(label, n).click());
function comment(value: string) {
  const field = document.querySelector('textarea')!;
  act(() => {
    Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')!.set!.call(field, value);
    field.dispatchEvent(new Event('input', { bubbles: true }));
  });
}

it('loads eligible stays across pages and submits one scoped HTTP-25 request with an independent overall score', async () => {
  request.mockResolvedValueOnce(page([
    { ...stay, group: 'PAST', bookingId: null, reservationStatus: null,
      reviewEligibilityStatus: null, reviewEligibleFrom: null },
    { ...stay, group: 'PENDING_AND_ACTIVE' },
  ], 'next'))
    .mockResolvedValueOnce(page([stay])).mockResolvedValueOnce(presets());
  await open();
  expect(button('Write a review')).toBeUndefined();
  await click('Load more stays');
  expect(request.mock.calls[1][0]).toBe('/api/v1/bookings?cursor=next');
  await click('Write a review');
  await rate('Room comfort', 5);
  expect(request.mock.calls[2][0]).toBe('/api/v1/review-options?category=ROOM&stars=5');
  await click('Quiet');
  await click('Clean');
  expect(button('Spacious').disabled).toBe(true);
  expect(button('Publish review').disabled).toBe(true);
  await rate('Overall rating', 4);
  comment('word '.repeat(1001));
  expect(button('Publish review').disabled).toBe(true);
  comment('restaurant '.repeat(1000).trim());
  expect(document.querySelector('#word-count')?.textContent).toContain('1,000 / 1,000 words');
  expect(button('Publish review').disabled).toBe(false);
  comment('😀'.repeat(20_000));
  expect(document.querySelector('form')?.textContent).not.toContain('characters');
  expect(button('Publish review').disabled).toBe(false);
  comment('😀'.repeat(20_000) + 'x');
  expect(document.querySelector('#comment-limit')?.textContent).toContain('20,000 characters');
  expect(document.querySelector('textarea')?.getAttribute('aria-describedby')).toContain('comment-limit');
  expect(button('Publish review').disabled).toBe(true);
  expect(document.querySelector('textarea')?.getAttribute('aria-invalid')).toBe('true');
  comment('A relaxing stay.');
  expect(document.querySelector('#comment-limit')).toBeNull();
  request.mockResolvedValueOnce(response({ reviewId: 'r1' })).mockResolvedValueOnce(page([published]));
  await act(async () => {
    const form = document.querySelector('form')!;
    form.requestSubmit();
    form.requestSubmit();
  });
  expect(request.mock.calls[3][0]).toBe('/api/v1/providers/p1/reviews?platformId=platform-14');
  expect(request.mock.calls[3][1]?.method).toBe('POST');
  expect(JSON.parse(String(request.mock.calls[3][1]?.body))).toEqual({
    sourceBookingId: 'b1', overall: 4, comment: 'A relaxing stay.',
    categoryRatings: [{ category: 'ROOM', score: 5, selectedOptionIds: ['quiet', 'clean'] }],
  });
  expect(request).toHaveBeenCalledTimes(5);
  expect(document.body.textContent).toContain('A relaxing stay.');
});

it('prefills and edits an owned review without changing its identity or discarding category scores', async () => {
  request.mockResolvedValueOnce(page([published])).mockResolvedValueOnce(presets())
    .mockResolvedValueOnce(response({ reviewId: 'r1' }));
  await open('/reviews/me');
  await click('Edit review');
  expect(button('Quiet').getAttribute('aria-pressed')).toBe('true');
  expect(document.querySelector('textarea')?.value).toBe(published.comment);
  expect(document.querySelector('#comment-limit')).toBeNull();
  comment('x'.repeat(20_001));
  expect(button('Save changes').disabled).toBe(true);
  expect(document.querySelector('#comment-limit')?.textContent).toContain('20,000 characters');
  comment('');
  expect(document.querySelector('#comment-limit')).toBeNull();
  await rate('Overall rating', 3);
  await click('Save changes');
  expect(request.mock.calls[2][0]).toBe('/api/v1/reviews/r1');
  expect(request.mock.calls[2][1]?.method).toBe('PATCH');
  expect(JSON.parse(String(request.mock.calls[2][1]?.body))).toEqual({
    overall: 3, comment: null, categoryRatings: published.categoryRatings,
  });
  expect(document.querySelector('[aria-label="3 out of 5 stars"]')).toBeTruthy();
  expect(document.body.textContent).not.toContain(published.comment);
});

it('ignores late options after a score change and blocks a stale booking after HTTP 409', async () => {
  let resolve!: (response: Response) => void;
  request.mockResolvedValueOnce(page([stay])).mockReturnValueOnce(new Promise<Response>(done => { resolve = done; }))
    .mockResolvedValueOnce(response({ category: 'ROOM', starGroup: '3', options: [{ optionId: 'ok', label: 'Average' }] }))
    .mockResolvedValueOnce(Response.json({ error: { code: 'REVIEW_NOT_ELIGIBLE', message: 'Stay cancelled.' } }, { status: 409 }));
  await open();
  await click('Write a review');
  await rate('Room comfort', 5);
  await rate('Room comfort', 3);
  await act(async () => resolve(presets()));
  expect(button('Quiet')).toBeUndefined();
  expect(button('Average')).toBeTruthy();
  await rate('Overall rating', 3);
  await click('Publish review');
  expect(document.querySelector('[role="alert"]')?.textContent).toContain('Stay cancelled.');
  expect(button('Publish review').disabled).toBe(true);
  request.mockResolvedValueOnce(page([]));
  await click('Refresh list');
  expect(document.body.textContent).toContain('No stays are ready to review.');
});

it('keeps submission unavailable while Booking is offline and supports keyboard ratings after retry', async () => {
  request.mockRejectedValueOnce(new TypeError('offline')).mockResolvedValueOnce(page([stay]));
  await open();
  expect(button('Write a review')).toBeUndefined();
  await click('Try again');
  await click('Write a review');
  const first = star('Overall rating', 1);
  first.focus();
  act(() => { first.dispatchEvent(new KeyboardEvent('keydown', { bubbles: true, key: 'End' })); });
  expect(document.activeElement).toBe(star('Overall rating', 5));
  expect(star('Overall rating', 5).getAttribute('aria-checked')).toBe('true');
  expect(button('Publish review').disabled).toBe(false);
});

it.each([[5, 4, '4-5'], [1, 2, '1-2']] as const)(
  'keeps presets from %i to %i and drops them when moving to three stars',
  async (from, to, group) => {
    const options = () => response({ category: 'ROOM', starGroup: group,
      options: [{ optionId: 'quiet', label: 'Quiet' }] });
    request.mockResolvedValueOnce(page([{ ...published, categoryRatings: [
      { category: 'ROOM', score: from, selectedOptionIds: ['quiet'] },
    ] }])).mockResolvedValueOnce(options()).mockResolvedValueOnce(options())
      .mockResolvedValueOnce(response({ category: 'ROOM', starGroup: '3', options: [] }))
      .mockResolvedValueOnce(response({ reviewId: 'r1' }));
    await open('/reviews/me');
    await click('Edit review');
    await rate('Room comfort', to);
    expect(button('Quiet').getAttribute('aria-pressed')).toBe('true');
    await rate('Room comfort', 3);
    await click('Save changes');
    expect(JSON.parse(String(request.mock.calls[4][1]?.body)).categoryRatings).toEqual([
      { category: 'ROOM', score: 3, selectedOptionIds: [] },
    ]);
  },
);

it('removes old preset IDs when switching star groups and lets the guest clear a category', async () => {
  request.mockResolvedValueOnce(page([published])).mockResolvedValueOnce(presets())
    .mockResolvedValueOnce(response({ category: 'ROOM', starGroup: '3', options: [] }))
    .mockResolvedValueOnce(response({ reviewId: 'r1' }));
  await open('/reviews/me');
  await click('Edit review');
  await rate('Room comfort', 3);
  expect(button('Quiet')).toBeUndefined();
  await click('Clear');
  await click('Save changes');
  expect(JSON.parse(String(request.mock.calls[3][1]?.body)).categoryRatings).toEqual([]);
});
