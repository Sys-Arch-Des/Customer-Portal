import { useCallback, useEffect, useRef, useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { notificationService, type Notification } from '../services/notificationService';

const TOAST_MS = 8000;

interface InboxState {
  items: Notification[];
  // undefined until the first page is loaded, null on the last page.
  nextCursor?: string | null;
}

//Newest first, one row per notification. A read notification never becomes unread again
export function mergeInbox(current: Notification[], incoming: Notification[]) {
  const byId = new Map(current.map(item => [item.notificationId, item]));
  for (const item of incoming) {
    const isRead = item.isRead || byId.get(item.notificationId)?.isRead === true;
    byId.set(item.notificationId, { ...item, isRead });
  }
  return [...byId.values()].sort((a, b) => Date.parse(b.createdAt) - Date.parse(a.createdAt));
}

//One customer's inbox: HTTP-14 plus live pushes. Everything is dropped when the customer signs out.
export function useInbox(customerId: string | undefined) {
  const [inbox, setInbox] = useState<InboxState>({ items: [] });
  const [toast, setToast] = useState<Notification | null>(null);
  const [allowed, setAllowed] = useState(true);
  const [loading, setLoading] = useState(false);
  const [failed, setFailed] = useState(false);
  const [readError, setReadError] = useState(false);
  const session = useRef<AbortController | null>(null);

  // Without a cursor this reads the newest page again and keeps the older pages already on screen.
  const load = useCallback(async (cursor: string | null = null) => {
    const signal = session.current?.signal;
    if (!signal) return;
    setLoading(true);
    try {
      const page = await notificationService.list(cursor, signal);
      if (signal.aborted) return;
      setInbox(({ items, nextCursor }) => ({
        items: mergeInbox(items, page.items),
        nextCursor: cursor || nextCursor === undefined ? page.nextCursor : nextCursor,
      }));
      setFailed(false);
    } catch (cause) {
      if (signal.aborted) return;
      if (cause instanceof HttpError && cause.status === 403) setAllowed(false);
      else setFailed(true);
    }
    setLoading(false);
  }, []);

  useEffect(() => {
    if (!customerId) return;
    const request = new AbortController();
    session.current = request;
    void load();
    return () => {
      request.abort();
      session.current = null;
      setInbox({ items: [] });
      setToast(null);
      setAllowed(true);
      setLoading(false);
      setFailed(false);
      setReadError(false);
    };
  }, [customerId, load]);

  // Starts after the first answer, because an admin gets 403 and has no live updates either.
  const answered = inbox.nextCursor !== undefined || failed;
  const live = Boolean(customerId) && allowed && answered;
  useEffect(() => {
    if (!live) return;
    return notificationService.listen(() => void load(), notification => {
      setInbox(current => ({ ...current, items: mergeInbox(current.items, [notification]) }));
      setToast(notification);
    });
  }, [live, load]);

  useEffect(() => {
    if (!toast) return;
    const timer = setTimeout(() => setToast(null), TOAST_MS);
    return () => clearTimeout(timer);
  }, [toast]);

  const markRead = useCallback(async (notification: Notification) => {
    const signal = session.current?.signal;
    if (!signal || notification.isRead) return;
    setReadError(false);
    try {
      const read = await notificationService.markRead(notification.notificationId);
      if (!signal.aborted) setInbox(current => ({ ...current, items: mergeInbox(current.items, [read]) }));
    } catch {
      if (!signal.aborted) setReadError(true);
    }
  }, []);

  return {
    items: inbox.items,
    loaded: inbox.nextCursor !== undefined,
    hasMore: Boolean(inbox.nextCursor),
    unread: inbox.items.filter(item => !item.isRead).length,
    available: Boolean(customerId) && allowed,
    toast, loading, failed, readError, markRead,
    refresh: () => load(),
    loadMore: () => load(inbox.nextCursor),
    closeToast: () => setToast(null),
  };
}

export type InboxValue = ReturnType<typeof useInbox>;