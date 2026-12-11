import { describe, expect, it } from 'vitest';
import { getErrorMessage, getFieldErrors, validateActivation, validateLogin, validateRegister } from './authValidation';

describe('auth client validation', () => {
  it('accepts a registration payload using the documented field rules', () => {
    expect(validateRegister({
      displayName: 'Ada Lovelace',
      email: 'ada@example.com',
      phone: '+84901234567',
      password: 'StrongPass8',
      countryCode: 'VN',
    })).toEqual({});
  });

  it('reports invalid fields before sending a registration request', () => {
    expect(validateRegister({ displayName: ' ', email: 'bad', phone: '0901234567', password: 'short', countryCode: '' })).toEqual({
      displayName: 'Enter your name.',
      email: 'Enter a valid email address.',
      phone: 'Use international format, for example +84901234567.',
      countryCode: 'Choose your country of residence.',
      password: 'Use 8 to 128 characters.',
    });
  });

  it('validates activation email and code without putting either in the route', () => {
    expect(validateActivation('person@example.com', '')).toEqual({ code: 'Enter the activation code from your email.' });
  });

  it('accepts email or E.164 phone for login and requires a password', () => {
    expect(validateLogin({ identifier: '+84901234567', password: 'secret' })).toEqual({});
    expect(validateLogin({ identifier: 'bad-value', password: '' })).toMatchObject({
      identifier: 'Enter a valid email address or phone number in international format.',
      password: 'Enter your password.',
    });
  });

  it('maps backend field errors for inline display and uses a safe fallback for unknown failures', () => {
    const backendFailure = { error: { message: 'Please correct the highlighted fields.', fieldErrors: [
      { field: 'email', message: 'Email is already registered.' },
    ] } };
    expect(getFieldErrors(backendFailure)).toEqual({ email: 'Email is already registered.' });
    expect(getErrorMessage(backendFailure)).toBe('Please correct the highlighted fields.');
    expect(getErrorMessage(new Error('internal detail'))).toBe('We could not complete that request. Please try again.');
  });
});
