import { expect, it } from 'vitest';
import { criteriaQuery, readCriteria, searchError } from './criteria';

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
