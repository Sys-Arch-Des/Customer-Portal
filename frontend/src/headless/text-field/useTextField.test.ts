import { describe, expect, it } from 'vitest';
import { getTextFieldError } from './useTextField';

describe('useTextField validation behavior', () => {
  it('requires non-whitespace input', () => {
    expect(getTextFieldError('   ', { required: true })).toBe('This field is required.');
    expect(getTextFieldError('RoomScanner', { required: true })).toBeNull();
  });

  it('enforces length before custom validation', () => {
    expect(getTextFieldError('long value', { maxLength: 4 })).toBe('Use 4 characters or fewer.');
    expect(getTextFieldError('x', { validate: () => 'Invalid value.' })).toBe('Invalid value.');
  });
});
