import { useCallback, useEffect, useRef, useState } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import { checkoutService } from '../../bookings/services/checkoutService';
import type { Notification } from '../services/notificationService';

// Opens the booking of a notification. It holds the PP booking ID, so HTTP-20 supplies the CP order ID.
// NotificationProvider shares one opener, so the last choice wins between the inbox and the toast.
export function useOpenBooking(customerId: string | undefined, markRead: (notification: Notification) => Promise<void>) {
  const navigate = useNavigate();
  const { pathname } = useLocation();
  const [opening, setOpening] = useState('');
  const latest = useRef(0);

  // Another page or customer makes a pending lookup useless.
  useEffect(() => () => {
    latest.current += 1;
    setOpening('');
  }, [customerId, pathname]);

  const open = useCallback(async (notification: Notification) => {
    const request = ++latest.current;
    setOpening(notification.notificationId);
    void markRead(notification);
    const stays = await checkoutService.stays(new AbortController().signal).catch(() => []);
    if (request !== latest.current) return;
    setOpening('');
    const stay = stays.find(({ bookingId }) => bookingId === notification.sourceId);
    void navigate(stay ? '/bookings/' + encodeURIComponent(stay.orderId) : '/bookings');
  }, [markRead, navigate]);

  return { opening, open };
}
