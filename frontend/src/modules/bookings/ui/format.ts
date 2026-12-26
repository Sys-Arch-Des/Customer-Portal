import type { Money } from '../services/bookingService';

/** Squad 7 properties are in Vietnam and Thailand, both on Indochina Time (UTC+7). */
const PROPERTY_TIME_ZONE = 'Asia/Ho_Chi_Minh';

export function money({ amount, currency }: Money, sign = '') {
  const format = new Intl.NumberFormat('en-GB', { style: 'currency', currency });
  const unit = 10 ** (format.resolvedOptions().maximumFractionDigits ?? 2);
  return sign + format.format(amount / unit);
}

/** "14:38 ICT": hold and payment deadlines in the properties' time zone, as in the design. */
export function holdTime(instant: string) {
  return new Intl.DateTimeFormat('en-GB', {
    hour: '2-digit', minute: '2-digit', hourCycle: 'h23', timeZone: PROPERTY_TIME_ZONE,
  }).format(new Date(instant)) + ' ICT';
}

export function nights(checkIn: string, checkOut: string) {
  return Math.round((Date.parse(checkOut) - Date.parse(checkIn)) / 86400000);
}

/** "18–20 Jan 2027" */
export function dateRange(checkIn: string, checkOut: string) {
  // ICU versions differ on spaces around the dash; the design uses "18–20 Jan 2027".
  return new Intl.DateTimeFormat('en-GB', { dateStyle: 'medium', timeZone: 'UTC' })
    .formatRange(new Date(checkIn), new Date(checkOut)).replace(/\s+–\s+/, '–');
}

/** "18–20 Jan 2027 · 2 nights" */
export function stayDates(checkIn: string, checkOut: string) {
  const count = nights(checkIn, checkOut);
  return dateRange(checkIn, checkOut) + ' · ' + count + (count === 1 ? ' night' : ' nights');
}

export function party(adults: number, children: number) {
  return [
    adults + (adults === 1 ? ' adult' : ' adults'),
    children ? children + (children === 1 ? ' child' : ' children') : '',
  ].filter(Boolean).join(' · ');
}

export function statusLabel(status?: string | null, fallback = 'Not reported') {
  return status ? status[0] + status.slice(1).replaceAll('_', ' ').toLowerCase() : fallback;
}

export function roomCount(rooms: number) {
  return rooms + (rooms === 1 ? ' room' : ' rooms');
}
