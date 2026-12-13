import type { LoginInput, RegisterInput } from '../services/authService';

export const residenceCountries = [
  { value: 'VN', label: 'Vietnam' },
  { value: 'TH', label: 'Thailand' },
] as const;

const emailPattern = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const registrationEmailPattern = /^[a-z\d_-]+@[a-z\d_-]+(?:\.[a-z\d_-]+)+$/i;
const phonePattern = /^\+[1-9]\d{1,14}$/;

export const passwordHint = 'Use at least 8 characters, with one uppercase letter, one number and one special character.';

export function normalizePhone(phone: string) {
  return phone.replace(/[\s-]/g, '');
}

export function validateRegistration(input: RegisterInput, repeatPassword: string): Record<string, string> {
  const errors: Record<string, string> = {};
  if (input.email.length >= 255 || !registrationEmailPattern.test(input.email)) {
    errors.email = 'Use one @ and a dot in the domain. Use letters, numbers, hyphens or underscores, and fewer than 255 characters.';
  }
  if (!phonePattern.test(input.phone)) errors.phone = 'Use an international number, for example +84912345678.';
  if (!residenceCountries.some(({ value }) => value === input.countryOfResidence)) {
    errors.countryOfResidence = 'Choose your country of residence.';
  }
  if (!input.birthday) errors.birthday = 'Enter your date of birth.';
  if (input.password.length < 8 || !/\p{Lu}/u.test(input.password)
      || !/[0-9]/.test(input.password) || !/[^\p{L}\p{N}\s]/u.test(input.password)) {
    errors.password = passwordHint;
  }
  if (!repeatPassword || input.password !== repeatPassword) errors.repeatPassword = 'Enter the same password again.';
  if (input.passportNumber) {
    if (input.passportNumber.length > 20) {
      errors.passportNumber = 'Passport number has at most 20 characters.';
    } else if (!/^[a-z0-9]+$/i.test(input.passportNumber)) {
      errors.passportNumber = 'Passport number uses letters and digits only.';
    }
  }
  return errors;
}

export function validateLogin(input: LoginInput): Record<string, string> {
  const errors: Record<string, string> = {};
  if (!emailPattern.test(input.identifier) && !phonePattern.test(input.identifier)) {
    errors.identifier = 'Enter an email address or an international phone number.';
  }
  if (!input.password) errors.password = 'Enter your password.';
  return errors;
}
