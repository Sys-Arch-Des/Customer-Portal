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

export function validStay({ checkIn, checkOut }: Stay) {
  return validDate(checkIn) && validDate(checkOut) && checkOut > checkIn;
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
  if (!validStay(criteria)) return 'Choose a check-out date after check-in.';
  if (![adults, children, rooms].every(Number.isSafeInteger) || adults < 1 || children < 0 || rooms < 1) {
    return 'Choose at least one adult and one room. Use whole numbers for guests and rooms.';
  }
  if (rooms > adults + children) return 'Choose no more rooms than guests.';
  return '';
}
