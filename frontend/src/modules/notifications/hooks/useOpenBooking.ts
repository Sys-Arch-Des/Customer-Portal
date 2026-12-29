import { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { checkoutService } from '../../bookings/services/checkoutService';
import type { Notification } from '../services/notificationService';

// Opens the booking of a notification. It holds the PP booking ID, so HTTP-20 supplies the CP order ID.
export function useOpenBooking(markRead: (notification: Notification) => Promise<void>) {
  const navigate = useNavigate();
  const [opening, setOpening] = useState('');

  async function open(notification: Notification) {
    if (opening) return;
    const from = window.location.pathname;
    setOpening(notification.notificationId);
    void markRead(notification);
    const stays = await checkoutService.stays(new AbortController().signal).catch(() => []);
    const stay = stays.find(({ bookingId }) => bookingId === notification.sourceId);
    setOpening('');
    // The customer may have opened another page meanwhile.
    if (window.location.pathname !== from) return;
    void navigate(stay ? '/bookings/' + encodeURIComponent(stay.orderId) : '/bookings');
  }

  return { opening, open };
}