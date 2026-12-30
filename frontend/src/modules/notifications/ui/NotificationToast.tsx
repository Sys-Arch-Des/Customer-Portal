import { useNavigate } from 'react-router-dom';
import { useButton } from '../../../headless/button/useButton';
import { useOpenBooking } from '../hooks/useOpenBooking';
import type { Notification } from '../services/notificationService';
import './notifications.css';

// The live region stays mounted, so screen readers announce a toast when it appears.
export function NotificationToast({ toast, markRead, onClose }: {
  toast: Notification | null;
  markRead: (notification: Notification) => Promise<void>;
  onClose: (id: string) => void;
}) {
  const navigate = useNavigate();
  const { opening, open } = useOpenBooking(markRead);
  const card = useButton({
    loading: Boolean(toast) && opening === toast?.notificationId,
    onPress: () => { if (toast) void follow(toast); },
  });

  async function follow(notification: Notification) {
    if (notification.sourceType === 'BOOKING') await open(notification);
    else void navigate('/notifications');
    onClose(notification.notificationId);
  }

  return (
    <div className="nt-toast-region" role="status">
      {toast && (
        <button {...card} className={'nt-toast' + (toast.type === 'BOOKING_CANCELLED' ? ' nt-toast--cancelled' : '')}>
          <span>
            <strong>{toast.title}</strong>
            <span>{toast.message}</span>
          </span>
          <svg viewBox="0 0 16 16" width="16" height="16" fill="none" stroke="currentColor" strokeWidth="1.8"
            strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
            <path d="M1.5 8h13M9 2.5 14.5 8 9 13.5" />
          </svg>
        </button>
      )}
    </div>
  );
}