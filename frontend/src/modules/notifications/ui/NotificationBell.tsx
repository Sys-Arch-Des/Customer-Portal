import { Link, useLocation } from 'react-router-dom';
import { useNotifications } from '../hooks/useNotifications';
import './notifications.css';

// Header link to the notification centre with the unread count. Hidden for guests and admins.
export function NotificationBell() {
  const inbox = useNotifications();
  const { pathname } = useLocation();
  if (!inbox?.available) return null;
  const count = inbox.unread > 9 ? '9+' : String(inbox.unread);
  return (
    <Link className="nt-bell" to="/notifications" aria-current={pathname === '/notifications' ? 'page' : undefined}
      aria-label={'Notifications' + (inbox.unread ? ', ' + count + ' unread' : '')}>
      <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" strokeWidth="1.8"
        strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
        <path d="M5 17h14l-1.6-2.6V10a5.4 5.4 0 0 0-10.8 0v4.4zM10 20.2h4" />
      </svg>
      {inbox.unread > 0 && <span aria-hidden="true">{count}</span>}
    </Link>
  );
}