import { afterEach, describe, expect, it, vi } from 'vitest';
import { setTokenProvider } from '../../../shared/http/httpClient';
import { reviewService } from './reviewService';

describe('reviewService transport integration', () => {
  afterEach(() => {
    setTokenProvider(() => null);
    vi.unstubAllGlobals();
  });

  it('uses the shared HTTP helper and keeps the JWE out of the URL', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(
      new Response(JSON.stringify({ data: { items: [], nextCursor: null } }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    );
    vi.stubGlobal('fetch', fetchMock);
    setTokenProvider(() => 'memory-only-jwe');

    await expect(reviewService.getMine()).resolves.toEqual({ items: [], nextCursor: null });

    const [url, init] = fetchMock.mock.calls[0];
    expect(String(url)).toBe('/api/v1/reviews/me');
    expect(String(url)).not.toContain('memory-only-jwe');
    expect(init?.headers).toMatchObject({ Authorization: 'Bearer memory-only-jwe' });
  });

  it('uses the cursor and limit query for the next page', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(
      new Response(JSON.stringify({ data: { items: [], nextCursor: null } }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    );
    vi.stubGlobal('fetch', fetchMock);

    await expect(reviewService.getMine({ cursor: 'next cursor', limit: 20 })).resolves.toEqual({ items: [], nextCursor: null });

    expect(String(fetchMock.mock.calls[0][0])).toBe('/api/v1/reviews/me?cursor=next+cursor&limit=20');
  });

  it('sends category and star count when requesting review options', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(
      new Response(JSON.stringify({ data: [] }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    );
    vi.stubGlobal('fetch', fetchMock);

    await expect(reviewService.getOptions('cleanliness', 4)).resolves.toEqual([]);
    expect(String(fetchMock.mock.calls[0][0])).toBe('/api/v1/review-options?category=cleanliness&stars=4');
  });

  it('sends write payloads using the HTTP-25 category rating shape', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(
      new Response(JSON.stringify({ data: { reviewId: 'review-1' } }), {
        status: 201,
        headers: { 'Content-Type': 'application/json' },
      }),
    );
    vi.stubGlobal('fetch', fetchMock);
    const payload = {
      sourceBookingId: 'booking-1',
      overall: 4,
      comment: 'A pleasant stay.',
      categoryRatings: [{ category: 'cleanliness', score: 4, selectedOptionIds: ['clean-1'] }],
    };

    await expect(reviewService.create('provider-1', payload)).resolves.toEqual({ reviewId: 'review-1' });

    const [url, init] = fetchMock.mock.calls[0];
    expect(String(url)).toBe('/api/v1/providers/provider-1/reviews');
    expect(init?.method).toBe('POST');
    expect(JSON.parse(String(init?.body))).toEqual(payload);
  });
});
