import { listenToBookingQueue } from '../../../shared/realtime/bookingQueue';

// A push invalidates the view. Only authenticated HTTP reads supply the new values. 
export function subscribeBookings(refresh: () => void) {
  // Refreshing on connect catches changes between the first read and subscribe, including reconnects.
  return listenToBookingQueue({ onConnect: refresh, onMessage: refresh });
}
