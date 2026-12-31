import { Link } from 'react-router-dom';
import { Action, ActionLink, Notice } from '../../bookings/ui/BookingParts';
import { useNotifications, type NotificationsValue } from '../hooks/useNotifications';
import type { Notification } from '../services/notificationService';
import { notificationText, StaySuggestions } from './StaySuggestions';
import './notifications.css';

const received = (instant: string) =>
  new Intl.DateTimeFormat('en-GB', { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(instant));

// "Notifications": the stored notifications, newest first (HTTP-14).
export function NotificationCentre() {
  const inbox = useNotifications();
  if (!inbox?.available) {
    return <Notice title="No notifications for this account">Only customers receive notifications.</Notice>;
  }
  const loading = !inbox.loaded && !inbox.failed;
  return (
    <>
      <header className="stay-intro bk-intro">
        <h1>Notifications</h1>
        <p role={loading ? 'status' : undefined}>
          {loading ? 'Checking for new updates…' : 'Updates about your bookings and favourite events.'}
        </p>
      </header>
      {loading ? <LoadingRows /> : <Inbox inbox={inbox} />}
    </>
  );
}

function Inbox({ inbox }: { inbox: NotificationsValue }) {
  const { items, loaded, loading, failed, readError, hasMore, opening, open, markRead, refresh, showOlder } = inbox;
  return (
    <div className="bk-single bk-single--wide">
      {failed && <Notice title="Could not load notifications" tone="danger" role="alert"
        actions={<Action primary loading={loading} onPress={() => void refresh()}>Retry</Action>}>
        Check your connection and try again.
      </Notice>}
      {readError && <p className="bk-problem" role="alert">We couldn’t mark this notification as read. Try again.</p>}
      {loaded && items.length === 0 && <Notice title="No notifications yet"
        actions={<ActionLink to="/bookings">View bookings</ActionLink>}>
        Check My bookings for the current status of your stay.
      </Notice>}
      {items.length > 0 && (
        <section aria-labelledby="nt-latest">
          <h2 className="nt-heading" id="nt-latest">Latest updates</h2>
          <ul className="nt-list">
            {items.map(item => <Row key={item.notificationId} item={item} opening={opening === item.notificationId}
              onOpen={() => void open(item)} onRead={() => void markRead(item)} />)}
          </ul>
        </section>
      )}
      {hasMore && !failed && <div><Action loading={loading} onPress={showOlder}>Show older</Action></div>}
    </div>
  );
}

// The first load: three placeholder rows. The introduction announces it to screen readers.
function LoadingRows() {
  return (
    <ul className="nt-loading" aria-hidden="true">
      {[1, 2, 3].map(row => <li key={row}><span /><span /></li>)}
    </ul>
  );
}

function Row({ item, opening, onOpen, onRead }: {
  item: Notification;
  opening: boolean;
  onOpen: () => void;
  onRead: () => void;
}) {
  return (
    <li>
      <h3>{item.title}</h3>
      <p>{notificationText(item)}</p>
      {item.event && <StaySuggestions providers={item.suggestedProviders ?? []} />}
      <div className="nt-status">
        {!item.isRead && <strong>Unread</strong>}
        <time dateTime={item.createdAt}>{received(item.createdAt)}</time>
      </div>
      <div className="bk-actions">
        {item.event && item.searchLink?.startsWith('/search?') &&
          <Link className="bk-button bk-button--primary" to={item.searchLink} onClick={onRead}>
            See all stays in {item.event.cityName}
          </Link>}
        {!item.isRead && <Action onPress={onRead}>Mark as read</Action>}
        {item.sourceType === 'BOOKING' && <Action loading={opening} onPress={onOpen}>View booking</Action>}
      </div>
    </li>
  );
}