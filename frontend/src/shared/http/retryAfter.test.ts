import { expect, it } from 'vitest';
import { parseRetryAfter } from './httpClient';

it('reads Retry-After as seconds or an HTTP date', () => {
  const now = Date.parse('2026-12-13T10:00:00Z');
  expect(parseRetryAfter('900', now)).toBe(900);
  expect(parseRetryAfter('Sun, 13 Dec 2026 10:02:00 GMT', now)).toBe(120);
  expect(parseRetryAfter('Sun, 13 Dec 2026 09:00:00 GMT', now)).toBe(0);
  expect(parseRetryAfter(null, now)).toBeUndefined();
  expect(parseRetryAfter('soon', now)).toBeUndefined();
});
