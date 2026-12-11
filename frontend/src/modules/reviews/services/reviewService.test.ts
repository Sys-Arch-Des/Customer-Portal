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
      new Response(JSON.stringify({ items: [], nextCursor: null }), {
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
});
