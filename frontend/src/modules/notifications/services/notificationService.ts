import { API } from '../../../shared/config/api';
import { http } from '../../../shared/http/httpClient';
import { listenToBookingQueue } from '../../../shared/realtime/bookingQueue';
import type { Money } from '../../bookings/services/bookingService';

// One provider that PP suggests for the city of an event.
export interface SuggestedProvider {
  providerId: string;
  name: string;
  category: string | null;
  logoUrl: string | null;
  pricePerNight: Money;
  overallRating: number | null;
}

//HTTP-14 item. A push on `/user/queue/booking-updates` has the same shape.
export interface Notification {
  notificationId: string;
  type: string;
  sourceType: 'BOOKING' | 'EVENT' | 'MEMBERSHIP';
  // The PP booking ID when `sourceType` is BOOKING, not the CP order ID.
  sourceId: string;
  title: string;
  message: string;
  isRead: boolean;
  createdAt: string;
  // Only a stay suggestion for a favourite event (`sourceType` EVENT) has these.
  event?: { name: string; cityName: string; venue: string; startDate: string; endDate: string };
  suggestedProviders?: SuggestedProvider[];
  searchLink?: string;
}

export interface NotificationPage { items: Notification[]; nextCursor: string | null }

function parsePush(body: string) {
  try {
    const notification = JSON.parse(body) as Partial<Notification> | null;
    return notification?.notificationId && notification.createdAt ? notification as Notification : null;
  } catch {
    return null;
  }
}

export const notificationService = {
  async list(cursor: string | null, signal: AbortSignal) {
    const query = new URLSearchParams({ limit: '20' });
    if (cursor) query.set('cursor', cursor);
    const page = await http.get<NotificationPage>(API.notifications + '?' + query, { signal });
    // The inbox is on every page, so a malformed answer must not reach the UI.
    if (!Array.isArray(page?.items)) throw new Error('Invalid notifications response');
    return { items: page.items, nextCursor: page.nextCursor ?? null };
  },
  markRead: (id: string) => http.patch<Notification>(API.notificationRead(id)),
  listen: (onConnect: () => void, onPush: (notification: Notification) => void) => listenToBookingQueue({
    onConnect,
    onMessage: body => {
      const notification = parsePush(body);
      if (notification) onPush(notification);
      else onConnect(); // read the inbox instead
    },
  }),
};