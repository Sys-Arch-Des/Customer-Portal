import { useCallback, useEffect, useRef, useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { catalogueService, type Provider } from '../services/catalogueService';
import type { Criteria } from '../criteria';

function failureMessage(error: unknown) {
  if (error instanceof HttpError) {
    if (error.status === 404) return 'This listing is no longer available.';
    if (error.status === 422 || error.status === 400) return 'Check the destination, dates and number of guests.';
  }
  return 'We couldn’t reach the catalogue. Please try again.';
}

// Each committed search has its own keyed component. Never append a late page to a new search.
export function useProviderSearch(criteria: Criteria) {
  const [items, setItems] = useState<Provider[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [more, setMore] = useState(false);
  const next = useRef<string | null>(null);
  const seen = useRef(new Set<string>());
  const pending = useRef<AbortController | null>(null);
  const button = useRef<HTMLButtonElement>(null);

  const load = useCallback(async () => {
    if (pending.current) return;
    const request = new AbortController();
    pending.current = request;
    setLoading(true);
    setError('');
    try {
      const page = await catalogueService.search(criteria, next.current, request.signal);
      if (request.signal.aborted) return;
      setItems(previous => {
        const unique = new Map(previous.map(item => [item.providerId, item]));
        for (const item of page.items) unique.set(item.providerId, item);
        return [...unique.values()];
      });
      const cursor = page.nextCursor;
      next.current = cursor && !seen.current.has(cursor) ? cursor : null;
      if (cursor) seen.current.add(cursor);
      setMore(Boolean(next.current));
    } catch (failure) {
      if (!request.signal.aborted) setError(failureMessage(failure));
    } finally {
      if (pending.current === request) {
        pending.current = null;
        setLoading(false);
      }
    }
  }, [criteria]);

  useEffect(() => {
    void load();
    return () => {
      pending.current?.abort();
      pending.current = null;
    };
  }, [load]);

  useEffect(() => {
    if (!button.current || !more || loading || error || typeof IntersectionObserver === 'undefined') return;
    const observer = new IntersectionObserver(([entry]) => {
      if (entry.isIntersecting && next.current) void load();
    }, { rootMargin: '120px' });
    observer.observe(button.current);
    return () => observer.disconnect();
  }, [load, more, loading, error]);

  return { items, loading, error, more, button, load };
}

export function useListing<T>(fetchListing: (signal: AbortSignal) => Promise<T>) {
  const [data, setData] = useState<T>();
  const [error, setError] = useState('');
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    const request = new AbortController();
    setError('');
    fetchListing(request.signal).then(result => {
      if (!request.signal.aborted) setData(result);
    }).catch(reason => {
      if (!request.signal.aborted) setError(failureMessage(reason));
    });
    return () => request.abort();
  }, [fetchListing, attempt]);
  return { data, error, retry: () => setAttempt(n => n + 1) };
}

export function useProviderRooms(id: string, criteria: Criteria) {
  return useListing(useCallback((signal: AbortSignal) => catalogueService.rooms(id, criteria, signal), [id, criteria]));
}

export function useRoomDetail(id: string, criteria: Criteria) {
  return useListing(useCallback((signal: AbortSignal) => catalogueService.room(id, criteria, signal), [id, criteria]));
}
