import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { scheduleSessionRefresh } from './scheduleSessionRefresh';

describe('session refresh scheduling', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it('refreshes before expiry and forwards the renewed credentials', async () => {
    const refresh = vi.fn().mockResolvedValue({ accessToken: 'renewed', refreshToken: 'rotated' });
    const onRefreshed = vi.fn();
    const onSessionEnded = vi.fn();
    scheduleSessionRefresh({ expiresAt: Date.now() + 60_000, refresh, onRefreshed, onSessionEnded, canRetry: () => false });
    await vi.advanceTimersByTimeAsync(29_999);
    expect(refresh).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1);
    expect(onRefreshed).toHaveBeenCalledWith({ accessToken: 'renewed', refreshToken: 'rotated' });
    await vi.advanceTimersByTimeAsync(30_000);
    expect(onSessionEnded).not.toHaveBeenCalled();
  });

  it('retries a transient failure and ends the session at expiry if refresh never succeeds', async () => {
    const refresh = vi.fn().mockRejectedValue(new TypeError('offline'));
    const onSessionEnded = vi.fn();
    scheduleSessionRefresh({
      expiresAt: Date.now() + 60_000, refresh, onRefreshed: vi.fn(), onSessionEnded, canRetry: () => true,
    });
    await vi.advanceTimersByTimeAsync(35_000);
    expect(refresh).toHaveBeenCalledTimes(2);
    expect(onSessionEnded).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(25_000);
    expect(onSessionEnded).toHaveBeenCalledOnce();
  });

  it('ends the session immediately after a rejected refresh that cannot be retried', async () => {
    const onSessionEnded = vi.fn();
    scheduleSessionRefresh({
      expiresAt: Date.now() + 60_000,
      refresh: vi.fn().mockRejectedValue(new Error('invalid refresh token')),
      onRefreshed: vi.fn(), onSessionEnded, canRetry: () => false,
    });
    await vi.advanceTimersByTimeAsync(30_000);
    expect(onSessionEnded).toHaveBeenCalledOnce();
  });

  it('aborts an in-flight refresh on logout and ignores a late response', async () => {
    let deliver!: (token: string) => void;
    const refresh = vi.fn((_signal: AbortSignal) => new Promise<string>((resolve) => { deliver = resolve; }));
    const onRefreshed = vi.fn();
    const onSessionEnded = vi.fn();
    const cancel = scheduleSessionRefresh({
      expiresAt: Date.now() + 60_000, refresh, onRefreshed, onSessionEnded, canRetry: () => false,
    });
    await vi.advanceTimersByTimeAsync(30_000);
    cancel();
    expect(refresh.mock.calls[0][0].aborted).toBe(true);
    deliver('late token');
    await vi.advanceTimersByTimeAsync(30_000);
    expect(onRefreshed).not.toHaveBeenCalled();
    expect(onSessionEnded).not.toHaveBeenCalled();
  });
});
