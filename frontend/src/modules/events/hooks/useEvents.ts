import { useCallback, useEffect, useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { eventService, type RegionalEvent } from '../services/eventService';

// locked: a Standard or expired customer. The server sends no event content with it.
export type EventProblem = 'locked' | 'missing' | 'failed';

function problemOf(cause: unknown): EventProblem {
  if (cause instanceof HttpError && cause.status === 403) return 'locked';
  if (cause instanceof HttpError && cause.status === 404) return 'missing';
  return 'failed';
}

function useLoaded<T>(read: (signal: AbortSignal) => Promise<T>) {
  const [data, setData] = useState<T | null>(null);
  const [problem, setProblem] = useState<EventProblem | null>(null);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const request = new AbortController();
    read(request.signal).then(loaded => {
      if (!request.signal.aborted) setData(loaded);
    }).catch((cause: unknown) => {
      if (!request.signal.aborted) setProblem(problemOf(cause));
    });
    return () => request.abort();
  }, [read, attempt]);

  const retry = useCallback(() => {
    setProblem(null);
    setAttempt(count => count + 1);
  }, []);

  return { data, setData, problem, setProblem, retry };
}

// HTTP-11: the ongoing and upcoming events, with the customer's favourites marked.
export function useEvents() {
  const { data: events, setData, problem, setProblem, retry } = useLoaded(eventService.list);
  const favourite = useFavourite(setProblem, (eventId, isFavourite) => setData(current => current
    && current.map(event => event.eventId === eventId ? { ...event, isFavourite } : event)));
  return { events, problem, retry, favourite };
}

export function useEvent(eventId: string) {
  const read = useCallback((signal: AbortSignal) => eventService.get(eventId, signal), [eventId]);
  const { data: event, setData, problem, setProblem, retry } = useLoaded<RegionalEvent>(read);
  const favourite = useFavourite(setProblem, (_, isFavourite) => setData(current => current
    && { ...current, isFavourite }));
  return { event, problem, retry, favourite };
}

export type Favourite = ReturnType<typeof useFavourite>;

// HTTP-13. Premium or the event can end while the page is open, so those answers replace the whole page.
function useFavourite(onProblem: (problem: EventProblem) => void, onChange: (id: string, favourite: boolean) => void) {
  const [pending, setPending] = useState('');
  const [error, setError] = useState('');

  async function change(eventId: string, isFavourite: boolean) {
    if (pending) return;
    setPending(eventId);
    setError('');
    try {
      await (isFavourite ? eventService.save(eventId) : eventService.remove(eventId));
      onChange(eventId, isFavourite);
    } catch (cause) {
      const problem = problemOf(cause);
      if (problem !== 'failed') onProblem(problem);
      else if (cause instanceof HttpError && cause.error.code === 'EVENT_ENDED') setError(cause.error.message);
      else setError('We couldn’t update your favourites. Try again.');
    } finally {
      setPending('');
    }
  }

  return { pending, error, save: (id: string) => change(id, true), remove: (id: string) => change(id, false) };
}
