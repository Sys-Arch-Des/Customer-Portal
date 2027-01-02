import type { RegionalEvent } from '../services/eventService';
import { countryName, monthName } from './eventFormat';

// An empty value means "any". month is YYYY-MM.
export interface EventFilters { country: string; city: string; month: string }

export const NO_FILTERS: EventFilters = { country: '', city: '', month: '' };

// Every month the event touches, so a festival from 30 May to 2 June is found in both.
export function eventMonths({ startDate, endDate }: Pick<RegionalEvent, 'startDate' | 'endDate'>) {
  const months: string[] = [];
  const last = endDate.slice(0, 7);
  for (let month = startDate.slice(0, 7); month <= last; month = nextMonth(month)) months.push(month);
  return months;
}

function nextMonth(month: string) {
  const [year, number] = month.split('-').map(Number);
  return number === 12 ? year + 1 + '-01' : year + '-' + String(number + 1).padStart(2, '0');
}

export function filterEvents(events: RegionalEvent[], { country, city, month }: EventFilters) {
  return events.filter(event => (!country || event.country === country) && (!city || event.city === city)
    && (!month || eventMonths(event).includes(month)));
}

const unique = (values: [string, string][]) => [...new Map(values)].map(([value, label]) => ({ value, label }));

// Only values that at least one event has. The cities follow the chosen country.
export function filterOptions(events: RegionalEvent[], country: string) {
  const byLabel = (a: { label: string }, b: { label: string }) => a.label.localeCompare(b.label);
  return {
    countries: unique(events.map(event => [event.country, countryName(event.country)])).sort(byLabel),
    cities: unique(events.filter(event => !country || event.country === country)
      .map(event => [event.city, event.cityName])).sort(byLabel),
    months: unique(events.flatMap(eventMonths).sort().map(month => [month, monthName(month)])),
  };
}
