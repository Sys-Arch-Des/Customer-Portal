export const REFRESH_TOKEN_KEY = 'cp.refreshToken';

export interface SessionStorageLike {
  getItem(key: string): string | null;
  setItem(key: string, value: string): void;
  removeItem(key: string): void;
}

/** Isolates the only session value persisted by the SPA: its refresh token. */
export function createSessionStore(storage: SessionStorageLike) {
  return {
    getRefreshToken: () => storage.getItem(REFRESH_TOKEN_KEY),
    setRefreshToken: (refreshToken: string) => storage.setItem(REFRESH_TOKEN_KEY, refreshToken),
    clear: () => storage.removeItem(REFRESH_TOKEN_KEY),
  };
}

export const sessionStore = createSessionStore({
  getItem: (key) => window.sessionStorage.getItem(key),
  setItem: (key, value) => window.sessionStorage.setItem(key, value),
  removeItem: (key) => window.sessionStorage.removeItem(key),
});
