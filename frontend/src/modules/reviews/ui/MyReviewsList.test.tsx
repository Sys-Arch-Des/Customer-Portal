// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import type { MyReview } from '../services/reviewService';
import { MyReviewsList } from './MyReviewsList';

const request = vi.fn<typeof fetch>();
let root: Root;

function review(reviewId: string, providerName: string, overall: number): MyReview {
  return {
    reviewId, providerId: 'provider-' + reviewId, providerName, overall,
    comment: null, categoryRatings: [], createdAt: '2026-12-01T10:00:00Z',
  };
}

const archiveButtons = () => document.querySelectorAll<HTMLButtonElement>('.review-card__archive');
const dialog = () => document.querySelector('dialog')!;
const confirmArchive = () => document.querySelector<HTMLButtonElement>('.review-archive__confirm')!;
const loadMore = () => document.querySelector<HTMLButtonElement>('.my-reviews__load-more')!;
const retry = () => document.querySelector<HTMLButtonElement>('[role="alert"] button')!;

beforeEach(async () => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.stubGlobal('fetch', request.mockReset());
  request.mockResolvedValueOnce(Response.json({ data: {
    items: [review('a', 'Pine House', 2), review('b', 'Valley House', 4)], nextCursor: 'page2',
  } }));
  root = createRoot(document.body.appendChild(document.createElement('div')));
  await act(async () => root.render(<MemoryRouter><MyReviewsList /></MemoryRouter>));
  expect(archiveButtons()).toHaveLength(2);
  request.mockClear();
});

afterEach(() => {
  act(() => root.unmount());
  document.body.replaceChildren();
  vi.unstubAllGlobals();
});

it('opens confirmation without archiving and allows each dismissal without a request', () => {
  const keep = dialog().querySelector('button')!;
  for (const dismiss of [
    () => keep.click(),
    () => dialog().dispatchEvent(new Event('cancel', { cancelable: true })),
    () => dialog().click(),
  ]) {
    act(() => archiveButtons()[0].click());
    expect(dialog().open).toBe(true);
    expect(keep.textContent).toBe('Keep review');
    expect(document.activeElement).toBe(keep);
    act(() => { dismiss(); });
    expect(dialog().open).toBe(false);
    expect(request).not.toHaveBeenCalled();
    expect(archiveButtons()).toHaveLength(2);
  }
});

it('sends one DELETE despite repeated confirmation and blocks other archives until it finishes', async () => {
  let finish!: (response: Response) => void;
  request.mockReturnValue(new Promise<Response>((resolve) => { finish = resolve; }));
  act(() => archiveButtons()[0].click());
  expect(request).not.toHaveBeenCalled();
  act(() => {
    confirmArchive().click();
    confirmArchive().click();
  });
  expect(dialog().open).toBe(false);
  expect(archiveButtons()[0].disabled).toBe(true);
  expect(archiveButtons()[1].disabled).toBe(true);
  expect(loadMore().disabled).toBe(true);
  act(() => {
    archiveButtons()[1].click();
    archiveButtons()[0].click();
  });
  expect(dialog().open).toBe(false);
  expect(request).toHaveBeenCalledExactlyOnceWith('/api/v1/reviews/a', expect.objectContaining({ method: 'DELETE' }));

  await act(async () => finish(new Response(null, { status: 204 })));
  expect(document.body.textContent).toContain('Your review was archived.');
  expect(document.body.textContent).not.toContain('Pine House');
  expect(document.body.textContent).toContain('Valley House');
  expect(archiveButtons()[0].disabled).toBe(false);
  expect(loadMore().disabled).toBe(false);
});

it('reopens confirmation for the failed review without sending a request until confirmed again', async () => {
  request.mockResolvedValueOnce(Response.json({
    error: { code: 'UNAVAILABLE', message: 'Archive unavailable', retryable: true },
  }, { status: 503 })).mockResolvedValueOnce(new Response(null, { status: 204 }));
  act(() => archiveButtons()[1].click());
  await act(async () => confirmArchive().click());
  expect(document.querySelector('[role="alert"]')?.textContent).toContain('Archive unavailable');
  expect(archiveButtons()).toHaveLength(2);
  act(() => retry().click());
  expect(request).toHaveBeenCalledTimes(1);
  expect(dialog().open).toBe(true);
  expect(dialog().textContent).toContain('Valley House');
  act(() => dialog().querySelector('button')!.click());
  expect(dialog().open).toBe(false);
  expect(archiveButtons()).toHaveLength(2);
  act(() => retry().click());
  expect(request).toHaveBeenCalledTimes(1);
  await act(async () => confirmArchive().click());
  expect(request.mock.calls.map(([url, init]) => [init?.method, url])).toEqual([
    ['DELETE', '/api/v1/reviews/b'], ['DELETE', '/api/v1/reviews/b'],
  ]);
  expect(document.querySelector('[role="alert"]')).toBeNull();
  expect(document.body.textContent).not.toContain('Valley House');
});

it('drops only the unavailable review when an archive retry returns REVIEW_NOT_FOUND', async () => {
  request.mockResolvedValueOnce(Response.json({
    error: { code: 'SERVICE_UNAVAILABLE', message: 'Try again later', retryable: true },
  }, { status: 503 })).mockResolvedValueOnce(Response.json({
    error: { code: 'REVIEW_NOT_FOUND', message: 'Review not found.', retryable: false },
  }, { status: 404 }));

  act(() => archiveButtons()[0].click());
  await act(async () => confirmArchive().click());
  expect(archiveButtons()).toHaveLength(2);
  act(() => retry().click());
  await act(async () => confirmArchive().click());

  expect(document.querySelector('[role="alert"]')).toBeNull();
  expect(document.body.textContent).not.toContain('Pine House');
  expect(document.body.textContent).toContain('Valley House');
  expect(document.body.textContent).not.toContain('Your review was archived.');
  expect(loadMore().disabled).toBe(false);
});

it('keeps the review and error on an unrelated 404', async () => {
  request.mockResolvedValueOnce(Response.json({
    error: { code: 'ROUTE_NOT_FOUND', message: 'Route missing', retryable: false },
  }, { status: 404 }));
  act(() => archiveButtons()[0].click());
  await act(async () => confirmArchive().click());
  expect(document.querySelector('[role="alert"]')?.textContent).toContain('Route missing');
  expect(archiveButtons()).toHaveLength(2);
});

it('retries the failed page with its cursor and keeps the reviews already loaded', async () => {
  request.mockResolvedValueOnce(Response.json({
    error: { code: 'UNAVAILABLE', message: 'Page unavailable', retryable: true },
  }, { status: 503 })).mockResolvedValueOnce(Response.json({ data: {
    items: [review('c', 'Lantern Courtyard', 5)], nextCursor: null,
  } }));
  await act(async () => loadMore().click());
  await act(async () => retry().click());
  expect(request.mock.calls.map(([url]) => url)).toEqual([
    '/api/v1/reviews/me?cursor=page2', '/api/v1/reviews/me?cursor=page2',
  ]);
  expect(archiveButtons()).toHaveLength(3);
  expect(document.querySelector('[role="alert"]')).toBeNull();
});

it('qualifies filter misses until the last page and shows a later match without clearing the filter', async () => {
  const rating = document.querySelector('select')!;
  function filterBy(stars: string) {
    rating.value = stars;
    act(() => { rating.dispatchEvent(new Event('change', { bubbles: true })); });
  }
  filterBy('5');
  expect(document.body.textContent).toContain('No loaded reviews match these filters.');
  request.mockResolvedValueOnce(Response.json({ data: {
    items: [review('c', 'Lantern Courtyard', 5)], nextCursor: null,
  } }));
  await act(async () => loadMore().click());
  expect(request.mock.calls[0][0]).toBe('/api/v1/reviews/me?cursor=page2');
  expect(archiveButtons()).toHaveLength(1);
  expect(document.body.textContent).toContain('Lantern Courtyard');
  filterBy('1');
  expect(document.body.textContent).toContain('No reviews match these filters.');
  expect(loadMore()).toBeNull();
});
