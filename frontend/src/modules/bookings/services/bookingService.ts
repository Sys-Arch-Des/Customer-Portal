import { API } from '../../../shared/config/api';
import { http } from '../../../shared/http/httpClient';

/** HTTP-20 fields used by the review picker. Keep the wire format here until M2-30 lands. */
export interface BookingStay {
  bookingId: string;
  providerId: string;
  platformId: string;
  providerName: string;
  group: string;
  reservationStatus: string;
  reviewEligibilityStatus: string;
  reviewEligibleFrom: string;
  checkIn: string;
  checkOut: string;
}

export function listBookings(cursor: string | null) {
  const query = cursor ? '?' + new URLSearchParams({ cursor }) : '';
  return http.get<{ items: BookingStay[]; nextCursor: string | null }>(API.bookings + query);
}
