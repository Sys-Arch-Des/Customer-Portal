import { Action, Notice } from '../../bookings/ui/BookingParts';
import type { InboxValue } from '../hooks/useInbox';
import { useNotifications } from '../hooks/useNotifications';
import { useOpenBooking } from '../hooks/useOpenBooking';
import type { Notification } from '../services/notificationService';
import './notifications.css';

const received = (instant: string) =>
  new Intl.DateTimeFormat('en-GB', { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(instant));

// "Notifications": the stored notifications, newest first (HTTP-14).
export function NotificationCentre() {
  const inbox = useNotifications();
  if (!inbox?.available) {
    return <Notice title="No notifications for this account">Only customers receive notifications.</Notice>;
  }
  return (
    <>
      <header className="stay-intro bk-intro">
        <h1>Notifications</h1>
        <p>Updates about your bookings.</p>
      </header>
      <Inbox inbox={inbox} />
    </>
  );
}

function Inbox({ inbox }: { inbox: InboxValue }) {
  const { items, loaded, loading, failed, readError, hasMore, markRead, refresh, showOlder } = inbox;
  const { opening, open } = useOpenBooking(markRead);
  return (
    <div className="bk-single bk-single--wide">
      {failed && <Notice title="We couldn’t load your notifications" tone="danger" role="alert"
        actions={<Action loading={loading} onPress={() => void refresh()}>Try again</Action>}>
        Check your connection and try again.
      </Notice>}
      {readError && <p className="bk-problem" role="alert">We couldn’t mark this notification as read. Try again.</p>}
      {!loaded && !failed && <p role="status">Loading notifications…</p>}
      {loaded && items.length === 0 && <Notice title="No notifications yet">
        We’ll tell you here when a booking is confirmed or cancelled.
      </Notice>}
      {items.length > 0 && (
        <ul className="nt-list">
          {items.map(item => <Row key={item.notificationId} item={item} opening={opening === item.notificationId}
            onOpen={() => void open(item)} onRead={() => void markRead(item)} />)}
        </ul>
      )}
      {hasMore && !failed && <div><Action loading={loading} onPress={showOlder}>Show older</Action></div>}
    </div>
  );
}

function Row({ item, opening, onOpen, onRead }: {
  item: Notification;
  opening: boolean;
  onOpen: () => void;
  onRead: () => void;
}) {
  return (
    <li className={item.isRead ? undefined : 'nt-unread'}>
      <div>
        <h2>{item.title}{!item.isRead && <span>Unread</span>}</h2>
        <p>{item.message}</p>
        <time dateTime={item.createdAt}>{received(item.createdAt)}</time>
      </div>
      <div className="bk-actions">
        {item.sourceType === 'BOOKING' && <Action loading={opening} onPress={onOpen}>View booking</Action>}
        {!item.isRead && <Action onPress={onRead}>Mark as read</Action>}
      </div>
    </li>
  );
}