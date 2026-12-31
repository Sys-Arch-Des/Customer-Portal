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
      <svg viewBox="0 0 22 22" width="22" height="22" fill="none" stroke="currentColor" strokeWidth="1.6"
        strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
        <path d="M3 16.6h16l-1.8-3.8V8.9a6.2 6.2 0 0 0-12.4 0v3.9zM8.8 19.2a2.7 2.7 0 0 0 4.4 0" />
      </svg>
      {inbox.unread > 0 && <span aria-hidden="true">{count}</span>}
    </Link>
  );
}