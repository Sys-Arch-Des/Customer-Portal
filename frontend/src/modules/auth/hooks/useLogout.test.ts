import { expect, it, vi } from 'vitest';
import { performLogout } from './useLogout';

it('starts server logout with the active session and clears it before the request completes', async () => {
  let fail!: (reason: Error) => void;
  const request = new Promise<void>((_resolve, reject) => { fail = reject; });
  const clearSession = vi.fn();
  const pending = performLogout(() => {
    expect(clearSession).not.toHaveBeenCalled();
    return request;
  }, clearSession);

  expect(clearSession).toHaveBeenCalledOnce();
  fail(new TypeError('Network unavailable'));
  await expect(pending).rejects.toThrow('Network unavailable');
  expect(clearSession).toHaveBeenCalledOnce();
});
