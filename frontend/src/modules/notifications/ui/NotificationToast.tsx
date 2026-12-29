import { useButton } from '../../../headless/button/useButton';
import { useOpenBooking } from '../hooks/useOpenBooking';
import type { Notification } from '../services/notificationService';
import './notifications.css';

// The live region stays mounted, so screen readers announce a toast when it appears.
export function NotificationToast({ toast, markRead, onClose }: {
  toast: Notification | null;
  markRead: (notification: Notification) => Promise<void>;
  onClose: () => void;
}) {
  const { opening, open } = useOpenBooking(markRead);
  const view = useButton({
    loading: Boolean(opening),
    onPress: () => { if (toast) void open(toast).then(onClose); },
  });
  const close = useButton({ onPress: onClose });
  return (
    <div className="nt-toast-region" role="status">
      {toast && (
        <section className="nt-toast" aria-label="New notification">
          <strong>{toast.title}</strong>
          <p>{toast.message}</p>
          <div>
            {toast.sourceType === 'BOOKING' && <button {...view}>View booking</button>}
            <button {...close}>Dismiss</button>
          </div>
        </section>
      )}
    </div>
  );
}