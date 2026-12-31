import type { GoogleProfileInput, LoginInput, RegisterInput } from '../services/authService';
import { callingCodes } from './callingCodes';

export const residenceCountries = [
  { value: 'VN', label: 'Vietnam' },
  { value: 'US', label: 'United States' },
] as const;

const emailPattern = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const registrationEmailPattern = /^[a-z\d_-]+@[a-z\d_-]+(?:\.[a-z\d_-]+)+$/i;
const phonePattern = /^\+[1-9]\d{1,14}$/;

export const passwordHint = 'Use at least 8 characters and at most 72 UTF-8 bytes, with one uppercase letter, one number and one special character.';

export function normalizePhone(phone: string) {
  return phone.replace(/[\s-]/g, '');
}

function isRegistrationPhone(phone: string) {
  if (!phonePattern.test(phone)) return false;
  const digits = phone.slice(1);
  for (let length = 1; length <= 3 && length < digits.length; length++) {
    if (callingCodes.has(Number(digits.slice(0, length)))) return digits.length - length <= 12;
  }
  return false;
}

export function validateRegistration(input: RegisterInput, repeatPassword: string): Record<string, string> {
  const errors: Record<string, string> = {};
  if (input.email.length >= 255 || !registrationEmailPattern.test(input.email)) {
    errors.email = 'Use one @ and a dot in the domain. Use letters, numbers, hyphens or underscores, and fewer than 255 characters.';
  }
  if (!isRegistrationPhone(input.phone)) {
    errors.phone = 'Use a valid international dialing code followed by up to 12 digits, for example +84912345678.';
  }
  if (!residenceCountries.some(({ value }) => value === input.countryOfResidence)) {
    errors.countryOfResidence = 'Choose your country of residence.';
  }
  if (!input.birthday) errors.birthday = 'Enter your date of birth.';
  if (new TextEncoder().encode(input.password).byteLength > 72) {
    errors.password = 'Use at most 72 UTF-8 bytes. Accented letters and emoji can take more than one byte.';
  } else if (input.password.length < 8 || !/\p{Lu}/u.test(input.password)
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

/** HTTP-04 step 2: the details Google does not provide. */
export function validateGoogleProfile(input: GoogleProfileInput): Record<string, string> {
  const errors: Record<string, string> = {};
  if (!isRegistrationPhone(input.phone)) {
    errors.phone = 'Use a valid international dialing code followed by up to 12 digits, for example +84912345678.';
  }
  if (!residenceCountries.some(({ value }) => value === input.countryOfResidence)) {
    errors.countryOfResidence = 'Choose your country of residence.';
  }
  if (!input.birthday) errors.birthday = 'Enter your date of birth.';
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
