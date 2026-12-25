import { beforeEach, expect, it, vi } from 'vitest';
import { clock, criteriaQuery, readCriteria, searchError, validStay } from './criteria';

beforeEach(() => {
  vi.spyOn(clock, 'today').mockReturnValue('2027-01-10');
});

const valid = 'city=hcmc&country=vn&checkIn=2027-01-18&checkOut=2027-01-20&adults=2';
const criteria = readCriteria(new URLSearchParams(valid));

it('normalizes keyword case and preserves supported filter groups without forwarding arbitrary parameters', () => {
  const params = new URLSearchParams(valid + '&q=+PINE+House+&roomTypes=BUNK_BED&roomTypes=DOUBLE_BED'
    + '&amenities=FREE_WIFI&amenities=KITCHEN&amenities=UNKNOWN&other=ignore');
  const output = criteriaQuery(readCriteria(params));
  expect(output.get('country')).toBe('VN');
  expect(output.get('q')).toBe('pine house');
  expect(output.getAll('roomTypes')).toEqual(['BUNK_BED', 'DOUBLE_BED']);
  expect(output.getAll('amenities')).toEqual(['FREE_WIFI', 'KITCHEN']);
  expect(output.has('other')).toBe(false);
  expect(searchError(readCriteria(output))).toBe('');
});

it.each([
  { city: '' }, { country: 'V' }, { checkIn: '2027-01-20' }, { checkOut: '2027-02-30' },
  { adults: 0 }, { adults: 1.5 }, { children: -1 }, { rooms: 3 },
])('rejects invalid search criteria %j', change => {
  expect(searchError({ ...criteria, ...change })).toBeTruthy();
});

it('refuses a check-in before today in property time and allows today', () => {
  expect(searchError({ ...criteria, checkIn: '2027-01-09', checkOut: '2027-01-11' }))
    .toBe('Choose a check-in date from today onwards.');
  expect(validStay({ checkIn: '2027-01-10', checkOut: '2027-01-11' })).toBe(true);
});

it('allows 30 nights and refuses 31 (D25)', () => {
  expect(validStay({ checkIn: '2027-01-10', checkOut: '2027-02-09' })).toBe(true);
  expect(searchError({ ...criteria, checkIn: '2027-01-10', checkOut: '2027-02-10' }))
    .toBe('A stay can be at most 30 nights.');
});

it('uses the date in Vietnam, not the browser time zone', () => {
  vi.mocked(clock.today).mockRestore();
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date('2027-01-09T17:30:00Z')); // 00:30 on 10 Jan in VN and TH
  try {
    expect(clock.today()).toBe('2027-01-10');
  } finally {
    vi.useRealTimers();
  }
});
