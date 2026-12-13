const REFRESH_BUFFER_MS = 30_000;
const RETRY_DELAY_MS = 5_000;

interface RefreshOptions<T> {
  expiresAt: number;
  refresh: (signal: AbortSignal) => Promise<T>;
  onRefreshed: (result: T) => void;
  onSessionEnded: () => void;
  canRetry: (error: unknown) => boolean;
}

/** Refresh once per access token. Cancel pending work when that token stops belonging to the session. */
export function scheduleSessionRefresh<T>(options: RefreshOptions<T>): () => void {
  const controller = new AbortController();
  let refreshTimer: ReturnType<typeof setTimeout> | undefined;
  let expiryTimer: ReturnType<typeof setTimeout> | undefined;

  const stop = () => {
    clearTimeout(refreshTimer);
    clearTimeout(expiryTimer);
    controller.abort();
  };

  const endSession = () => {
    stop();
    options.onSessionEnded();
  };

  async function attemptRefresh() {
    try {
      const result = await options.refresh(controller.signal);
      if (controller.signal.aborted) return;
      if (Date.now() >= options.expiresAt) {
        endSession();
        return;
      }
      options.onRefreshed(result);
      stop();
    } catch (error) {
      if (controller.signal.aborted) return;
      if (!options.canRetry(error)) {
        endSession();
      } else if (Date.now() + RETRY_DELAY_MS < options.expiresAt) {
        refreshTimer = setTimeout(attemptRefresh, RETRY_DELAY_MS);
      }
    }
  }

  const remaining = options.expiresAt - Date.now();
  if (remaining <= 0) {
    endSession();
  } else {
    const lead = Math.min(REFRESH_BUFFER_MS, remaining / 2);
    expiryTimer = setTimeout(endSession, remaining);
    refreshTimer = setTimeout(attemptRefresh, remaining - lead);
  }
  return stop;
}
