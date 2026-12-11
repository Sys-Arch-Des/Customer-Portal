import { describe, expect, it } from 'vitest';
import { isButtonDisabled } from './useButton';

describe('useButton disabled behavior', () => {
  it('disables for explicit disabled or loading states', () => {
    expect(isButtonDisabled()).toBe(false);
    expect(isButtonDisabled(true)).toBe(true);
    expect(isButtonDisabled(false, true)).toBe(true);
  });
});
