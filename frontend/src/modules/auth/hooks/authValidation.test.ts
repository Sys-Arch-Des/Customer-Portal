import { describe, expect, it } from 'vitest';
import { normalizePhone, validateLogin, validateRegistration } from './authValidation';

describe('auth form validation', () => {
  it('accepts the formatted international phone shown in the registration design', () => {
    const phone = normalizePhone('+84 912-345-678');
    expect(phone).toBe('+84912345678');
    expect(validateRegistration({
      email: 'guest@example.test', phone,
      countryOfResidence: 'VN', birthday: '2000-06-15', password: 'Example1!',
    }, 'Example1!')).toEqual({});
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
});
