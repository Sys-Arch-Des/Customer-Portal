import { describe, expect, it } from 'vitest';
import { ACCESS_TOKEN_LIFETIME_MS, REFRESH_SAFETY_MARGIN_MS, SILENT_REFRESH_DELAY_MS } from './SessionProvider';

describe('silent refresh timing', () => {
  it('refreshes one minute before the 15-minute access token lifetime ends', () => {
    expect(ACCESS_TOKEN_LIFETIME_MS).toBe(15 * 60 * 1000);
    expect(REFRESH_SAFETY_MARGIN_MS).toBe(60 * 1000);
    expect(SILENT_REFRESH_DELAY_MS).toBe(14 * 60 * 1000);
  });
});
