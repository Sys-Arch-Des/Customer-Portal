import type { RegionalEvent } from '../services/eventService';

type Place = Pick<RegionalEvent, 'cityName' | 'province' | 'country'>;
type Period = Pick<RegionalEvent, 'startDate' | 'endDate'>;

const format = (options: Intl.DateTimeFormatOptions) =>
  new Intl.DateTimeFormat('en-GB', { ...options, timeZone: 'UTC' });
const countries = new Intl.DisplayNames('en', { type: 'region' });

export function countryName(code: string) {
  return countries.of(code) ?? code;
}

export function day(date: string) {
  return format({ dateStyle: 'medium' }).format(new Date(date));
}

// "12–15 Mar 2027", or one date for an event of one day.
export function period({ startDate, endDate }: Period) {
  return format({ dateStyle: 'medium' }).formatRange(new Date(startDate), new Date(endDate));
}

export function place({ cityName, country }: Place) {
  return cityName + ', ' + countryName(country);
}

export function region({ cityName, province, country }: Place) {
  return [cityName, province, countryName(country)].filter(Boolean).join(', ');
}

export function monthName(month: string) {
  return format({ month: 'long', year: 'numeric' }).format(new Date(month + '-01'));
}
