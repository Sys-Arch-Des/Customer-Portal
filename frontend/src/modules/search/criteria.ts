export const roomTypes = {
  BUNK_BED: 'Bunk',
  SINGLE_TWIN_BED: 'Single/Twin',
  DOUBLE_BED: 'Double',
};

export const amenities = {
  FREE_WIFI: 'Free Wi-Fi',
  PRIVATE_BATHROOM: 'Private bathroom',
  AIR_CONDITIONING: 'Air conditioning',
  DISABLED_FACILITIES: 'Accessible facilities',
  KITCHEN: 'Kitchen',
  WASHING_MACHINE: 'Washing machine',
  PETS_ALLOWED: 'Pets allowed',
};

export interface Stay {
  checkIn: string;
  checkOut: string;
}

export interface Criteria extends Stay {
  country: string;
  city: string;
  adults: number;
  children: number;
  rooms: number;
  q: string;
  roomTypes: string[];
  amenities: string[];
}

type Fields = Pick<URLSearchParams, 'get' | 'getAll'>;

export function readCriteria(params: Fields): Criteria {
  return {
    country: (params.get('country') ?? 'VN').trim().toUpperCase(),
    city: params.get('city')?.trim() ?? '',
    checkIn: params.get('checkIn') ?? '',
    checkOut: params.get('checkOut') ?? '',
    adults: Number(params.get('adults') ?? 2),
    children: Number(params.get('children') ?? 0),
    rooms: Number(params.get('rooms') ?? 1),
    q: params.get('q')?.trim().toLowerCase() ?? '',
    roomTypes: params.getAll('roomTypes').filter(type => Object.hasOwn(roomTypes, type)),
    amenities: params.getAll('amenities').filter(item => Object.hasOwn(amenities, item)),
  };
}

export function criteriaQuery(criteria: Criteria) {
  const { country, city, checkIn, checkOut, adults, children, rooms, q } = criteria;
  const params = new URLSearchParams({
    country, city, checkIn, checkOut, adults: String(adults), children: String(children), rooms: String(rooms),
  });
  if (q) params.set('q', q);
  for (const type of criteria.roomTypes) params.append('roomTypes', type);
  for (const service of criteria.amenities) params.append('amenities', service);
  return params;
}

function validDate(date: string) {
  return /^\d{4}-\d{2}-\d{2}$/.test(date) && Number.isFinite(Date.parse(date))
    && new Date(date).toISOString().slice(0, 10) === date;
}

/** CP contract D25: a stay is at most 30 nights. */
export const MAX_NIGHTS = 30;

/**
 * Today's date (YYYY-MM-DD) where the properties are. VN and TH are both UTC+7, so the customer's own time zone
 * does not decide which check-in dates are in the past (M2-67). Tests replace `clock.today`.
 */
export const clock = {
  today: () => new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Ho_Chi_Minh' }).format(new Date()),
};

/** The day after `date` (YYYY-MM-DD), for the check-out `min`. */
export function nextDay(date: string) {
  return new Date(Date.parse(date) + 86_400_000).toISOString().slice(0, 10);
}

function nightsBetween(checkIn: string, checkOut: string) {
  return Math.round((Date.parse(checkOut) - Date.parse(checkIn)) / 86_400_000);
}

/** The first broken date rule, or '' when the stay is valid. Same rules as HTTP-15 to HTTP-18. */
export function stayError({ checkIn, checkOut }: Stay) {
  if (!validDate(checkIn) || !validDate(checkOut) || checkOut <= checkIn) {
    return 'Choose a check-out date after check-in.';
  }
  if (checkIn < clock.today()) return 'Choose a check-in date from today onwards.';
  if (nightsBetween(checkIn, checkOut) > MAX_NIGHTS) return 'A stay can be at most ' + MAX_NIGHTS + ' nights.';
  return '';
}

export function validStay(stay: Stay) {
  return stayError(stay) === '';
}

export function fitsStay(
  { availableQuantity, capacity }: { availableQuantity: number; capacity: number },
  { adults, children, rooms }: Criteria,
) {
  return availableQuantity >= rooms && capacity * rooms >= adults + children;
}

export function searchError(criteria: Criteria) {
  const { city, country, adults, children, rooms } = criteria;
  if (!city || !/^[A-Z]{2}$/.test(country)) return 'Enter a city and a two-letter country code.';
  const dates = stayError(criteria);
  if (dates) return dates;
  if (![adults, children, rooms].every(Number.isSafeInteger) || adults < 1 || children < 0 || rooms < 1) {
    return 'Choose at least one adult and one room. Use whole numbers for guests and rooms.';
  }
  if (rooms > adults + children) return 'Choose no more rooms than guests.';
  return '';
}

export function bookablePartner(platformId: string) {
  return platformId === 'platform-sq1-pp' || platformId === 'platform-sq5-pp';
}
