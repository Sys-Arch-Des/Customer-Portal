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
  const { opening, open } = useOpenBooking(markRead);
  const view = useButton({
    loading: Boolean(toast) && opening === toast?.notificationId,
    onPress: () => { if (toast) void open(toast).then(() => onClose(toast.notificationId)); },
  });
  const close = useButton({ onPress: () => { if (toast) onClose(toast.notificationId); } });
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