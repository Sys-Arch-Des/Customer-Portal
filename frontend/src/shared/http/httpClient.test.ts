import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { HttpError, http, setTokenProvider } from './httpClient';

const fetchMock = vi.fn<typeof fetch>();

function response(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

describe('shared HTTP helper', () => {
  beforeEach(() => {
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
    setTokenProvider(() => null);
  });

  afterEach(() => {
    setTokenProvider(() => null);
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('sends supported methods with optional headers and JSON bodies where allowed', async () => {
    const calls = [
      { invoke: () => http.get('/resource', { headers: { 'X-Trace': 'get' } }), method: 'GET', body: undefined },
      { invoke: () => http.post('/resource', { method: 'POST' }, { headers: { 'X-Trace': 'post' } }), method: 'POST', body: { method: 'POST' } },
      { invoke: () => http.put('/resource', { method: 'PUT' }, { headers: { 'X-Trace': 'put' } }), method: 'PUT', body: { method: 'PUT' } },
      { invoke: () => http.patch('/resource', { method: 'PATCH' }, { headers: { 'X-Trace': 'patch' } }), method: 'PATCH', body: { method: 'PATCH' } },
      { invoke: () => http.delete('/resource', { body: { method: 'DELETE' }, headers: { 'X-Trace': 'delete' } }), method: 'DELETE', body: { method: 'DELETE' } },
    ];

    for (const [index, call] of calls.entries()) {
      fetchMock.mockResolvedValueOnce(response({ data: { ok: true } }));
      await call.invoke();
      const [, init] = fetchMock.mock.calls[index];
      expect(init?.method).toBe(call.method);
      expect(init?.headers).toMatchObject({ 'X-Trace': call.method.toLowerCase() });
      expect(init?.body).toBe(call.body === undefined ? undefined : JSON.stringify(call.body));
    }
  });

  it('sends the in-memory JWE only in the Authorization header', async () => {
    setTokenProvider(() => 'access-jwe');
    fetchMock.mockResolvedValueOnce(response({ data: { ok: true } }));

    await http.get('/api/v1/reviews/me');

    const [url, init] = fetchMock.mock.calls[0];
    expect(String(url)).toBe('/api/v1/reviews/me');
    expect(String(url)).not.toContain('access-jwe');
    expect(init?.headers).toMatchObject({ Authorization: 'Bearer access-jwe' });
  });

  it('unwraps the CP API success envelope in the shared transport', async () => {
    const payload = { items: [{ reviewId: 'r-1' }], nextCursor: null };
    fetchMock.mockResolvedValueOnce(response({ data: payload }));

    await expect(http.get('/api/v1/reviews/me')).resolves.toEqual(payload);
  });

  it('rejects secret-like query parameters before making a request', async () => {
    await expect(http.get('/api/v1/auth/refresh?refresh_token=secret')).rejects.toThrow(/Sensitive values/);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('maps error responses to HttpError without logging request data', async () => {
    const log = vi.spyOn(console, 'log');
    const warn = vi.spyOn(console, 'warn');
    const errorLog = vi.spyOn(console, 'error');
    fetchMock.mockResolvedValueOnce(response({ error: { code: 'UNAUTHORIZED', message: 'Sign in again', retryable: false } }, 401));

    try {
      await http.get('/private');
      throw new Error('Expected the request to reject.');
    } catch (error) {
      expect(error).toBeInstanceOf(HttpError);
      expect(error).toMatchObject({
        status: 401,
        error: { code: 'UNAUTHORIZED', message: 'Sign in again' },
      });
    }
    expect(log).not.toHaveBeenCalled();
    expect(warn).not.toHaveBeenCalled();
    expect(errorLog).not.toHaveBeenCalled();
  });
});
