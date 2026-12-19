import type { BookingStay } from '../../bookings/services/bookingService';

export function eligible(stay: BookingStay, now = Date.now()) {
  return Boolean(stay.bookingId && stay.providerId && stay.platformId)
    && stay.group === 'NOT_REVIEWED'
    && stay.reviewEligibilityStatus === 'ELIGIBLE'
    && (stay.reservationStatus === 'APPROVED' || stay.reservationStatus === 'COMPLETED')
    && Date.parse(stay.reviewEligibleFrom) <= now;
}

export function togglePreset(ids: string[], id: string) {
  if (ids.includes(id)) return ids.filter(value => value !== id);
  return ids.length < 2 ? [...ids, id] : ids;
}

export function wordCount(comment: string) {
  return comment.match(/\S+/gu)?.length ?? 0;
}
