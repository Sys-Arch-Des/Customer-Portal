import { useCallback, useEffect, useState } from 'react';
import { listBookings } from '../../bookings/services/bookingService';
import { reviewService } from '../services/reviewService';

type Page<T> = { items: T[]; nextCursor: string | null };

function usePages<T>(load: (cursor: string | null) => Promise<Page<T>>) {
  const [items, setItems] = useState<T[]>([]);
  const [cursor, setCursor] = useState<string | null>(null);
  const [next, setNext] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [failed, setFailed] = useState(false);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let active = true;
    setLoading(true);
    setFailed(false);
    load(cursor).then(page => {
      if (!active) return;
      if (!Array.isArray(page?.items)) throw new Error('Invalid page');
      setItems(previous => cursor ? [...previous, ...page.items] : page.items);
      setNext(page.nextCursor);
    }).catch(() => {
      if (active) setFailed(true);
    }).finally(() => {
      if (active) setLoading(false);
    });
    return () => { active = false; };
  }, [load, cursor, attempt]);

  return {
    items, loading, failed, hasMore: Boolean(next),
    retry: () => setAttempt(n => n + 1),
    loadMore: () => setCursor(next),
    reload: () => {
      setItems([]);
      setCursor(null);
      setNext(null);
      setAttempt(n => n + 1);
    },
  };
}

export function useReviewStays() {
  return usePages(listBookings);
}

export function useProviderReviews(providerId: string) {
  const load = useCallback((cursor: string | null) =>
    reviewService.getForProvider(providerId, { cursor }), [providerId]);
  return usePages(load);
}
