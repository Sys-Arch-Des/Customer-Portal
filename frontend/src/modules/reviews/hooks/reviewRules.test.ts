import { expect, it } from 'vitest';
import { eligible, togglePreset, wordCount } from './reviewRules';

const stay = {
  bookingId: 'b', providerId: 'p', platformId: 'platform-14', providerName: 'Pine House',
  group: 'NOT_REVIEWED', reservationStatus: 'APPROVED', reviewEligibilityStatus: 'ELIGIBLE',
  reviewEligibleFrom: '2026-12-01T00:00:00+07:00', checkIn: '2026-12-01', checkOut: '2026-12-03',
};

it('requires a qualifying booking and respects the first eligible instant with offset', () => {
  const start = Date.parse('2026-11-30T17:00:00Z');
  expect(eligible(stay, start - 1)).toBe(false);
  expect(eligible(stay, start)).toBe(true);
  expect(eligible({ ...stay, reservationStatus: 'COMPLETED' }, start)).toBe(true);
  for (const change of [
    { bookingId: '' }, { platformId: '' }, { providerId: '' }, { group: 'PAST' },
    { group: 'PENDING_AND_ACTIVE' }, { reservationStatus: 'PENDING' },
    { reservationStatus: 'CANCELLED_BY_PROVIDER' }, { reviewEligibleFrom: 'invalid' },
    { reviewEligibilityStatus: 'NOT_ELIGIBLE' }, { reviewEligibilityStatus: 'UNKNOWN' },
  ]) expect(eligible({ ...stay, ...change }, start)).toBe(false);
});

it('limits each preset selection to two distinct IDs and supports removal', () => {
  expect(togglePreset(['a', 'b'], 'c')).toEqual(['a', 'b']);
  expect(togglePreset(['a', 'b'], 'a')).toEqual(['b']);
});

it('counts words separated by Unicode whitespace', () => {
  expect(wordCount(' \t\n ')).toBe(0);
  expect(wordCount('one\u00a0two\nthree')).toBe(3);
});
