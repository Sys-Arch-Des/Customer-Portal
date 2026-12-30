import { useCallback, useEffect, useRef, useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { notificationService, type Notification } from '../services/notificationService';

const TOAST_MS = 8000;
const PAGE_ROWS = 20;
// The bell shows 9+ from here, so a higher count is not needed.
const UNREAD_CAP = 10;

interface InboxState {
  // Every notification from the newest down to nextCursor, without gaps.
  items: Notification[];
  // undefined until the first page is loaded, null when the oldest one is loaded.
  nextCursor?: string | null;
}

// Newest first, one row per notification. A read notification never becomes unread again.
export function mergeInbox(current: Notification[], incoming: Notification[]) {
  const byId = new Map(current.map(item => [item.notificationId, item]));
  for (const item of incoming) {
    const isRead = item.isRead || byId.get(item.notificationId)?.isRead === true;
    byId.set(item.notificationId, { ...item, isRead });
  }
  return [...byId.values()].sort((a, b) => Date.parse(b.createdAt) - Date.parse(a.createdAt));
}

const countUnread = (items: Notification[]) => items.filter(item => !item.isRead).length;

// One customer's inbox: HTTP-14 plus live pushes. Everything is dropped when the customer signs out.
export function useInbox(customerId: string | undefined) {
  const [inbox, setInbox] = useState<InboxState>({ items: [] });
  const [rows, setRows] = useState(PAGE_ROWS);
  const [toast, setToast] = useState<Notification | null>(null);
  const [allowed, setAllowed] = useState(true);
  const [loading, setLoading] = useState(false);
  const [failed, setFailed] = useState(false);
  const [readError, setReadError] = useState(false);
  const session = useRef<AbortController | null>(null);
  // Notifications read over HTTP: ID to isRead. A push is not one of them, because older ones may be missing below it.
  const known = useRef(new Map<string, boolean>());

  const load = useCallback(async (read: (signal: AbortSignal) => Promise<void>) => {
    const signal = session.current?.signal;
    if (!signal) return;
    setLoading(true);
    try {
      await read(signal);
      if (signal.aborted) return;
      setFailed(false);
    } catch (cause) {
      if (signal.aborted) return;
      if (cause instanceof HttpError && cause.status === 403) setAllowed(false);
      else setFailed(true);
    }
    setLoading(false);
  }, []);

  const remember = useCallback((items: Notification[]) => items.forEach(({ notificationId, isRead }) =>
    known.current.set(notificationId, isRead || known.current.get(notificationId) === true)), []);

  // Reads from the newest page down to the first known notification, so nothing missed offline is left out.
  // Goes on to the oldest known unread one, because another tab or device may have read it.
  const refresh = useCallback(() => load(async signal => {
    const fresh: Notification[] = [];
    const unchecked = new Set([...known.current].filter(([, isRead]) => !isRead).map(([id]) => id));
    let cursor: string | null = null;
    let overlaps = false;
    do {
      const page = await notificationService.list(cursor, signal);
      if (signal.aborted) return;
      fresh.push(...page.items);
      cursor = page.nextCursor;
      overlaps ||= page.items.some(item => known.current.has(item.notificationId));
      page.items.forEach(item => unchecked.delete(item.notificationId));
    } while (cursor && known.current.size > 0 && (!overlaps || unchecked.size > 0));
    remember(fresh);
    setInbox(current => ({
      items: mergeInbox(current.items, fresh),
      nextCursor: overlaps ? current.nextCursor : cursor,
    }));
  }), [load, remember]);

  const loadOlder = useCallback((cursor: string) => load(async signal => {
    const page = await notificationService.list(cursor, signal);
    if (signal.aborted) return;
    remember(page.items);
    setInbox(current => ({
      items: mergeInbox(current.items, page.items),
      nextCursor: current.nextCursor === cursor ? page.nextCursor : current.nextCursor,
    }));
  }), [load, remember]);

  useEffect(() => {
    if (!customerId) return;
    const request = new AbortController();
    session.current = request;
    void refresh();
    return () => {
      request.abort();
      session.current = null;
      known.current.clear();
      setInbox({ items: [] });
      setRows(PAGE_ROWS);
      setToast(null);
      setAllowed(true);
      setLoading(false);
      setFailed(false);
      setReadError(false);
    };
  }, [customerId, refresh]);

  // Reads older pages while the bell or the list needs them. HTTP-14 returns no unread total.
  const unread = countUnread(inbox.items);
  const { nextCursor } = inbox;
  const needsOlder = !failed && (unread < UNREAD_CAP || inbox.items.length < rows);
  useEffect(() => {
    if (nextCursor && needsOlder) void loadOlder(nextCursor);
  }, [nextCursor, needsOlder, loadOlder]);

  // Starts after the first answer, because an admin gets 403 and has no live updates either.
  const answered = nextCursor !== undefined || failed;
  const live = Boolean(customerId) && allowed && answered;
  useEffect(() => {
    if (!live) return;
    return notificationService.listen(() => void refresh(), notification => {
      setInbox(current => ({ ...current, items: mergeInbox(current.items, [notification]) }));
      setToast(notification);
    });
  }, [live, refresh]);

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
      if (signal.aborted) return;
      if (known.current.has(read.notificationId)) remember([read]);
      setInbox(current => ({ ...current, items: mergeInbox(current.items, [read]) }));
    } catch {
      if (!signal.aborted) setReadError(true);
    }
  }, [remember]);

  return {
    items: inbox.items.slice(0, rows),
    loaded: nextCursor !== undefined,
    hasMore: Boolean(nextCursor) || inbox.items.length > rows,
    unread,
    available: Boolean(customerId) && allowed,
    toast, loading, failed, readError, markRead, refresh,
    showOlder: () => setRows(count => count + PAGE_ROWS),
    closeToast: (id: string) => setToast(current => current?.notificationId === id ? null : current),
  };
}

export type InboxValue = ReturnType<typeof useInbox>;
