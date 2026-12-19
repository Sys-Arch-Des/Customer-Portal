import { describe, expect, it } from 'vitest';
import { createSessionStore, REFRESH_TOKEN_KEY, type SessionStorageLike } from './sessionStore';

function createMemoryStorage(): SessionStorageLike & { values: Map<string, string> } {
  const values = new Map<string, string>();
  return {
    values,
    getItem: (key) => values.get(key) ?? null,
    setItem: (key, value) => { values.set(key, value); },
    removeItem: (key) => { values.delete(key); },
  };
}

describe('sessionStore', () => {
  it('persists only the refresh token and clears it on sign-out', () => {
    const storage = createMemoryStorage();
    const store = createSessionStore(storage);

    store.setRefreshToken('refresh-secret');
    expect(store.getRefreshToken()).toBe('refresh-secret');
    expect([...storage.values.keys()]).toEqual([REFRESH_TOKEN_KEY]);

    store.clear();
    expect(store.getRefreshToken()).toBeNull();
  });
});
