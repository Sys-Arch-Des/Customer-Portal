import { describe, expect, it } from 'vitest';
import { isAllowedSelectValue, type SelectOption } from './useSelect';

const options: SelectOption[] = [
  { value: 'all', label: 'All' },
  { value: 'inactive', label: 'Inactive', disabled: true },
];

describe('useSelect value behavior', () => {
  it('accepts empty placeholders when enabled and known active options', () => {
    expect(isAllowedSelectValue('', options)).toBe(true);
    expect(isAllowedSelectValue('all', options)).toBe(true);
  });

  it('rejects unknown values, disabled options, and disallowed empty values', () => {
    expect(isAllowedSelectValue('', options, false)).toBe(false);
    expect(isAllowedSelectValue('missing', options)).toBe(false);
    expect(isAllowedSelectValue('inactive', options)).toBe(false);
  });
});
