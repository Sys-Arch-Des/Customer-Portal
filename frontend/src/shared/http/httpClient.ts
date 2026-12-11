import { API_BASE_URL } from '../config/api';

/** Error shape returned by the CP backend (API contract §1.2). */
export interface ApiError {
  code: string;
  message: string;
  retryable: boolean;
  fieldErrors?: { field: string; message: string }[];
}

export class HttpError extends Error {
  constructor(public readonly status: number, public readonly error: ApiError) {
    super(error.message);
  }
}

type Method = 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';
type TokenProvider = () => string | null;

let tokenProvider: TokenProvider = () => null;

/** The session layer registers how to read the current access JWE. The HTTP helper never stores it. */
export function setTokenProvider(provider: TokenProvider) {
  tokenProvider = provider;
}

interface RequestOptions {
  body?: unknown;
  headers?: Record<string, string>;
  idempotencyKey?: string;
}

/**
 * Shared REST helper (FE-S03). Every module service uses it for GET, POST, PUT, PATCH and DELETE,
 * so the bearer token, JSON handling and error mapping live in one place.
 */
async function request<T>(method: Method, path: string, options: RequestOptions = {}): Promise<T> {
  const token = tokenProvider();
  const headers: Record<string, string> = { Accept: 'application/json', ...options.headers };
  if (options.body !== undefined) headers['Content-Type'] = 'application/json';
  if (token) headers.Authorization = `Bearer ${token}`;
  if (options.idempotencyKey) headers['Idempotency-Key'] = options.idempotencyKey;

  const response = await fetch(API_BASE_URL + path, {
    method,
    headers,
    body: options.body === undefined ? undefined : JSON.stringify(options.body),
  });

  if (response.status === 204) return undefined as T;
  const data = await response.json().catch(() => null);
  if (!response.ok) {
    const error: ApiError = data?.error ?? { code: 'HTTP_' + response.status, message: response.statusText, retryable: response.status >= 500 };
    throw new HttpError(response.status, error);
  }
  return data as T;
}

export const http = {
  get: <T>(path: string, options?: RequestOptions) => request<T>('GET', path, options),
  post: <T>(path: string, body?: unknown, options?: RequestOptions) => request<T>('POST', path, { ...options, body }),
  put: <T>(path: string, body?: unknown, options?: RequestOptions) => request<T>('PUT', path, { ...options, body }),
  patch: <T>(path: string, body?: unknown, options?: RequestOptions) => request<T>('PATCH', path, { ...options, body }),
  delete: <T>(path: string, options?: RequestOptions) => request<T>('DELETE', path, options),
};
