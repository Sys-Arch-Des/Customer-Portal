import { describe, expect, it } from 'vitest';
import { normalizePhone, validateGoogleProfile, validateLogin, validateRegistration } from './authValidation';

describe('auth form validation', () => {
  const registration = {
    email: 'guest@example.test', phone: '+84912345678',
    countryOfResidence: 'VN', birthday: '2000-06-15', password: 'Example1!',
  };

  it('accepts US residence and rejects TH for both local and Google registration', () => {
    const us = { ...registration, countryOfResidence: 'US', phone: '+12025550123' };
    const retired = { ...us, countryOfResidence: 'TH' };
    expect(validateRegistration(us, us.password)).toEqual({});
    expect(validateGoogleProfile(us)).toEqual({});
    expect(validateRegistration(retired, retired.password)).toHaveProperty('countryOfResidence');
    expect(validateGoogleProfile(retired)).toHaveProperty('countryOfResidence');
  });

  it.each(['+1', '+84', '+855'])('limits the national number after %s to 12 digits', (code) => {
    const phone = code + '9'.repeat(12);
    expect(validateRegistration({ ...registration, phone }, registration.password)).toEqual({});
    expect(validateRegistration({ ...registration, phone: phone + '9' }, registration.password)).toHaveProperty('phone');
  });

  it.each(['+84', '+999123456'])('rejects an incomplete or unsupported dialing code in %s', (phone) => {
    expect(validateRegistration({ ...registration, phone }, registration.password)).toHaveProperty('phone');
  });

  it.each([
    ['ASCII', 'Aa1!' + 'a'.repeat(68)],
    ['multibyte', 'Aa1!' + 'é'.repeat(34)],
  ])('accepts 72 UTF-8 bytes and rejects 73 for %s passwords', (_, password) => {
    expect(validateRegistration({ ...registration, password }, password)).toEqual({});
    const tooLong = password + 'a';
    expect(validateRegistration({ ...registration, password: tooLong }, tooLong).password).toContain('72 UTF-8 bytes');
  });

  it('accepts the formatted international phone shown in the registration design', () => {
    const phone = normalizePhone('+84 912 345 678');
    expect(phone).toBe('+84912345678');
    expect(normalizePhone('+84 912-345-678')).toBe(phone);
    expect(validateRegistration({ ...registration, phone }, registration.password)).toEqual({});
  });

  it('reports invalid registration values by field', () => {
    const errors = validateRegistration({
      email: 'guest', phone: '0912345678', countryOfResidence: 'ZZ', birthday: '', password: '',
    }, '');
    expect(Object.keys(errors)).toEqual(['email', 'phone', 'countryOfResidence', 'birthday', 'password', 'repeatPassword']);
  });

  it('rejects passwords without the shown complexity and rejects a mismatch separately', () => {
    const input = {
      email: 'guest@example.test', phone: '+84912345678',
      countryOfResidence: 'VN', birthday: '2000-06-15', password: 'example1!',
    };
    expect(validateRegistration(input, input.password)).toHaveProperty('password');
    const valid = { ...input, password: 'Example1!' };
    expect(validateRegistration(valid, 'Example2!')).toHaveProperty('repeatPassword');
  });

  it('accepts either an email or an international phone as the login identifier', () => {
    expect(validateLogin({ identifier: 'guest@example.test', password: 'example only' })).toEqual({});
    expect(validateLogin({ identifier: '+66812345678', password: 'example only' })).toEqual({});
    expect(validateLogin({ identifier: 'unknown', password: '' })).toHaveProperty('identifier');
  });

  it('mirrors Identity’s optional passport number rules', () => {
    const input = {
      email: 'guest@example.test', phone: '+84912345678',
      countryOfResidence: 'VN', birthday: '2000-06-15', password: 'Example1!',
    };
    expect(validateRegistration({ ...input, passportNumber: 'A123' }, input.password)).toEqual({});
    expect(validateRegistration({ ...input, passportNumber: 'A-123' }, input.password)).toHaveProperty(
      'passportNumber', 'Passport number uses letters and digits only.',
    );
    expect(validateRegistration({ ...input, passportNumber: 'A'.repeat(21) }, input.password)).toHaveProperty(
      'passportNumber', 'Passport number has at most 20 characters.',
    );
  });

  it('asks a new Google customer only for the details Google does not provide (HTTP-04)', () => {
    const profile = { phone: '+84912345678', countryOfResidence: 'VN', birthday: '2000-06-15' };
    expect(validateGoogleProfile(profile)).toEqual({});
    expect(validateGoogleProfile({ ...profile, passportNumber: 'A123' })).toEqual({});
    expect(Object.keys(validateGoogleProfile({ phone: '0912', countryOfResidence: 'TH', birthday: '' })).sort())
      .toEqual(['birthday', 'countryOfResidence', 'phone']);
    expect(validateGoogleProfile({ ...profile, passportNumber: 'A-123' })).toHaveProperty('passportNumber');
  });
});
