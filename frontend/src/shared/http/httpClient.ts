import { API_BASE_URL } from '../config/api';

/** Error shape returned by the CP backend (API contract §1.2). */
export interface ApiError {
  code: string;
  message: string;
  retryable: boolean;
  fieldErrors?: { field: string; message: string }[];
  /** HTTP-03 `423 ACCOUNT_LOCKED`: when sign-in unlocks (UTC ISO 8601). */
  lockedUntil?: string;
}

export class HttpError extends Error {
  constructor(
    public readonly status: number,
    public readonly error: ApiError,
    /** Seconds from the `Retry-After` header (`429`, `423`, `503`), when the server sent one. */
    public readonly retryAfterSeconds?: number,
    /** Server time in epoch milliseconds from the response Date header, when available. */
    public readonly serverTimeMs?: number,
  ) {
    super(error.message);
  }
}

/** Reads `Retry-After` as delay seconds or an HTTP date. */
export function parseRetryAfter(value: string | null, now = Date.now()): number | undefined {
  if (!value) return undefined;
  const trimmed = value.trim();
  if (/^\d+$/.test(trimmed)) return Number(trimmed);
  const date = Date.parse(trimmed);
  return Number.isNaN(date) ? undefined : Math.max(0, Math.ceil((date - now) / 1000));
}

type Method = 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';
type TokenProvider = () => string | null;

let tokenProvider: TokenProvider = () => null;

/** The session layer registers how to read the current access JWE. The HTTP helper never stores it. */
export function setTokenProvider(provider: TokenProvider) {
  tokenProvider = provider;
}

/** Read the current in-memory JWE at STOMP connect time, including on reconnect. */
export function currentAccessToken() {
  return tokenProvider();
}

export interface HttpRequestOptions {
  body?: unknown;
  headers?: Record<string, string>;
  idempotencyKey?: string;
  signal?: AbortSignal;
}

const SENSITIVE_QUERY_KEY = /token|password|secret|authorization|credential|jwe|jwt|api[-_]?key/i;

/** Secrets belong in headers or request bodies, never in a URL that can be retained by proxies. */
export function assertSafeApiPath(path: string): void {
  if (!path.startsWith('/') || path.startsWith('//') || path.includes('#')) {
    throw new TypeError('API paths must be relative paths without fragments');
  }

  const query = path.split('?', 2)[1];
  if (!query) return;

  for (const key of new URLSearchParams(query).keys()) {
    if (SENSITIVE_QUERY_KEY.test(key)) {
      throw new TypeError('Sensitive values must not be sent in URL query parameters');
    }
  }
}

/**
 * Shared REST helper (FE-S03). Every module service uses it for GET, POST, PUT, PATCH and DELETE,
 * so the bearer token, JSON handling and error mapping live in one place.
 */
async function request<T>(method: Method, path: string, options: HttpRequestOptions = {}): Promise<T> {
  assertSafeApiPath(path);
  const token = tokenProvider();
  const headers: Record<string, string> = {
    Accept: 'application/json',
    ...(options.body === undefined ? {} : { 'Content-Type': 'application/json' }),
    ...options.headers,
  };
  if (token) headers.Authorization = `Bearer ${token}`;
  if (options.idempotencyKey) headers['Idempotency-Key'] = options.idempotencyKey;

  const baseUrl = API_BASE_URL.replace(/\/+$/, '');
  const response = await fetch(baseUrl + path, {
    method,
    headers,
    signal: options.signal,
    body: options.body === undefined ? undefined : JSON.stringify(options.body),
  });

  if (response.status === 204) return undefined as T;
  const data = await response.json().catch(() => null);
  if (!response.ok) {
    const error: ApiError = data?.error ?? { code: 'HTTP_' + response.status, message: response.statusText, retryable: response.status >= 500 };
    const date = Date.parse(response.headers.get('Date') ?? '');
    const serverTimeMs = Number.isFinite(date) ? date : undefined;
    const retryAfterSeconds = parseRetryAfter(response.headers.get('Retry-After'), serverTimeMs);
    throw new HttpError(response.status, error, retryAfterSeconds, serverTimeMs);
  }
  if (data !== null && typeof data === 'object' && Object.hasOwn(data, 'data')) {
    return data.data as T;
  }
  return data as T;
}

export const http = {
  get: <T>(path: string, options?: Omit<HttpRequestOptions, 'body'>) => request<T>('GET', path, options),
  post: <T>(path: string, body?: unknown, options?: HttpRequestOptions) => request<T>('POST', path, { ...options, body }),
  put: <T>(path: string, body?: unknown, options?: HttpRequestOptions) => request<T>('PUT', path, { ...options, body }),
  patch: <T>(path: string, body?: unknown, options?: HttpRequestOptions) => request<T>('PATCH', path, { ...options, body }),
  delete: <T>(path: string, options?: HttpRequestOptions) => request<T>('DELETE', path, options),
};
