import { expect, it } from 'vitest';
import { eventMonths, filterEvents, filterOptions, NO_FILTERS } from './hooks/eventFilters';
import { period, region } from './hooks/eventFormat';
import type { RegionalEvent } from './services/eventService';

const event = (eventId: string, more: Partial<RegionalEvent>): RegionalEvent => ({
  eventId, name: eventId, description: 'd', city: 'viet-tri', cityName: 'Viet Tri', province: 'Phu Tho', country: 'VN',
  venue: 'v', startDate: '2027-04-12', endDate: '2027-04-14', isFavourite: false, ...more,
});
const temple = event('temple', {});
const fireworks = event('fireworks', { city: 'da-nang', cityName: 'Da Nang', province: null,
  startDate: '2027-05-30', endDate: '2027-07-14' });
const lanterns = event('lanterns', { city: 'chicago', cityName: 'Chicago', province: 'Illinois', country: 'US',
  startDate: '2026-12-31', endDate: '2027-01-02' });
const all = [lanterns, temple, fireworks];
const ids = (filters: Partial<typeof NO_FILTERS>) => filterEvents(all, { ...NO_FILTERS, ...filters })
  .map(({ eventId }) => eventId);

it('finds an event in every month it touches, also across a new year', () => {
  expect(eventMonths(fireworks)).toEqual(['2027-05', '2027-06', '2027-07']);
  expect(eventMonths(lanterns)).toEqual(['2026-12', '2027-01']);
  expect(ids({ month: '2027-06' })).toEqual(['fireworks']);
});

it('combines country, city and month', () => {
  expect(ids({})).toEqual(['lanterns', 'temple', 'fireworks']);
  expect(ids({ country: 'VN' })).toEqual(['temple', 'fireworks']);
  expect(ids({ country: 'VN', city: 'da-nang' })).toEqual(['fireworks']);
  expect(ids({ country: 'US', month: '2027-04' })).toEqual([]);
});

it('offers only values that an event has, and the cities of the chosen country', () => {
  expect(filterOptions(all, '').countries.map(({ label }) => label)).toEqual(['United States', 'Vietnam']);
  expect(filterOptions(all, 'VN').cities.map(({ value }) => value)).toEqual(['da-nang', 'viet-tri']);
  expect(filterOptions(all, '').months[0]).toEqual({ value: '2026-12', label: 'December 2026' });
});

it('writes local dates and the region without empty parts', () => {
  // The space around the dash depends on the ICU version.
  expect(period(temple).replace(/\s*–\s*/, '–')).toBe('12–14 Apr 2027');
  expect(period(event('one day', { endDate: '2027-04-12' }))).toBe('12 Apr 2027');
  expect(region(temple)).toBe('Viet Tri, Phu Tho, Vietnam');
  expect(region(fireworks)).toBe('Da Nang, Vietnam');
});
