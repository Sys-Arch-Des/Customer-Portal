import { afterEach, describe, expect, it, vi } from 'vitest';
import { setTokenProvider } from '../../../shared/http/httpClient';
import { reviewService, type ReviewWritePayload } from './reviewService';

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
      new Response(JSON.stringify({
        data: {
          category: 'SERVICE',
          starGroup: '4-5',
          options: [{ optionId: 'service-1', label: 'Helpful staff' }],
        },
      }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    );
    vi.stubGlobal('fetch', fetchMock);

    await expect(reviewService.getOptions('SERVICE', 4)).resolves.toEqual({
      category: 'SERVICE',
      starGroup: '4-5',
      options: [{ optionId: 'service-1', label: 'Helpful staff' }],
    });
    expect(String(fetchMock.mock.calls[0][0])).toBe('/api/v1/review-options?category=SERVICE&stars=4');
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
      categoryRatings: [{ category: 'SERVICE', score: 4, selectedOptionIds: ['service-1'] }],
    } satisfies ReviewWritePayload;

    await expect(reviewService.create('provider-1', payload)).resolves.toEqual({ reviewId: 'review-1' });

    const [url, init] = fetchMock.mock.calls[0];
    expect(String(url)).toBe('/api/v1/providers/provider-1/reviews');
    expect(init?.method).toBe('POST');
    expect(JSON.parse(String(init?.body))).toEqual(payload);
  });

  it('scopes both HTTP-23 and HTTP-25 to the selected platform without changing the write body', async () => {
    const fetchMock = vi.fn<typeof fetch>()
      .mockResolvedValueOnce(Response.json({ data: { items: [], nextCursor: null } }))
      .mockResolvedValueOnce(Response.json({ data: { reviewId: 'review-1' } }, { status: 201 }));
    vi.stubGlobal('fetch', fetchMock);
    const scope = { platformId: 'partner & 2' };
    const payload = { sourceBookingId: 'booking-1', overall: 5, categoryRatings: [] };
    await reviewService.getForProvider('p1', { ...scope, limit: 50 });
    await reviewService.create('p1', payload, scope);
    const path = '/api/v1/providers/p1/reviews?platformId=partner+%26+2';
    expect(String(fetchMock.mock.calls[0][0])).toBe(path + '&limit=50');
    expect(String(fetchMock.mock.calls[1][0])).toBe(path);
    expect(JSON.parse(String(fetchMock.mock.calls[1][1]?.body))).toEqual(payload);
  });

  it('archives only the selected review and accepts the empty HTTP-27 response', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetchMock);
    setTokenProvider(() => 'memory-only-jwe');

    await expect(reviewService.archive('review-2')).resolves.toBeUndefined();

    expect(fetchMock).toHaveBeenCalledExactlyOnceWith('/api/v1/reviews/review-2', expect.objectContaining({
      method: 'DELETE',
      headers: expect.objectContaining({ Authorization: 'Bearer memory-only-jwe' }),
    }));
  });
});
