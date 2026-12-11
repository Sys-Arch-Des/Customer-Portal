import { describe, expect, it } from 'vitest';
import { isSelectable } from './useRatingInput';

describe('useRatingInput selection rule', () => {
  it('accepts integers 1 to 5', () => {
    expect([1, 2, 3, 4, 5].every((n) => isSelectable(n))).toBe(true);
  });

  it('ignores 0, 6, decimals and read-only input', () => {
    expect(isSelectable(0)).toBe(false);
    expect(isSelectable(6)).toBe(false);
    expect(isSelectable(4.5)).toBe(false);
    expect(isSelectable(3, true)).toBe(false);
  });
});
