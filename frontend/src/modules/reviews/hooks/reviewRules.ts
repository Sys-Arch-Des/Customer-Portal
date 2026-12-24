import type { BookingStay } from '../../bookings/services/bookingService';

export type ReviewStay = BookingStay & { bookingId: string; reviewEligibleFrom: string };

export function eligible(stay: BookingStay, now = Date.now()): stay is ReviewStay {
  return Boolean(stay.bookingId && stay.providerId && stay.platformId)
    && stay.group === 'NOT_REVIEWED'
    && stay.reviewEligibilityStatus === 'ELIGIBLE'
    && (stay.reservationStatus === 'APPROVED' || stay.reservationStatus === 'COMPLETED')
    && stay.reviewEligibleFrom !== null && Date.parse(stay.reviewEligibleFrom) <= now;
}

/** HTTP-24 uses the same options for every score within a group. */
export function starGroup(score: number) {
  return score <= 2 ? '1-2' : score === 3 ? '3' : '4-5';
}

export function togglePreset(ids: string[], id: string) {
  if (ids.includes(id)) return ids.filter(value => value !== id);
  return ids.length < 2 ? [...ids, id] : ids;
}

export function wordCount(comment: string) {
  return comment.match(/\S+/gu)?.length ?? 0;
}
