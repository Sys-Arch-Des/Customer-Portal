import { useCallback, useEffect, useState } from 'react';
import { subscribeBookings } from '../services/bookingUpdates';

/** Re-read the current view on reconnect, a booking push or a manual refresh. */
export function useBookingUpdates<T>(read: (signal: AbortSignal) => Promise<T>) {
  const [revision, setRevision] = useState(0);
  const refresh = useCallback(() => setRevision(value => value + 1), []);
  const [data, setData] = useState<T>();
  const [loading, setLoading] = useState(true);
  const [failed, setFailed] = useState(false);

  useEffect(() => subscribeBookings(refresh), [refresh]);
  useEffect(() => {
    const request = new AbortController();
    const { signal } = request;
    setLoading(true);
    setFailed(false);
    read(signal).then(value => {
      if (!signal.aborted) setData(value);
    }).catch(() => {
      if (!signal.aborted) {
        setData(undefined);
        setFailed(true);
      }
    }).finally(() => {
      if (!signal.aborted) setLoading(false);
    });
    return () => request.abort();
  }, [read, revision]);

  return { data, failed, loading, refresh };
}
