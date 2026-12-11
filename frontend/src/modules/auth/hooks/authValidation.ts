import type { HttpError } from '../../../shared/http/httpClient';

const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const E164_PATTERN = /^\+[1-9]\d{7,14}$/;

export interface RegisterValues {
  displayName: string;
  email: string;
  phone: string;
  password: string;
  countryCode: string;
}

export interface LoginValues {
  identifier: string;
  password: string;
}

export type FieldErrors = Record<string, string>;

export function validateRegister(values: RegisterValues): FieldErrors {
  const errors: FieldErrors = {};
  const name = values.displayName.trim();
  if (!name) errors.displayName = 'Enter your name.';
  else if (name.length > 100) errors.displayName = 'Use 100 characters or fewer.';

  const email = values.email.trim();
  if (!email) errors.email = 'Enter your email address.';
  else if (email.length > 254 || !EMAIL_PATTERN.test(email)) errors.email = 'Enter a valid email address.';

  if (!values.phone.trim()) errors.phone = 'Enter your phone number.';
  else if (!E164_PATTERN.test(values.phone.trim())) errors.phone = 'Use international format, for example +84901234567.';

  if (!values.countryCode) errors.countryCode = 'Choose your country of residence.';

  if (!values.password) errors.password = 'Enter a password.';
  else if (values.password.length < 8 || values.password.length > 128) errors.password = 'Use 8 to 128 characters.';
  else if (!/[a-z]/.test(values.password) || !/[A-Z]/.test(values.password) || !/\d/.test(values.password)) {
    errors.password = 'Include an uppercase letter, a lowercase letter and a number.';
  }
  return errors;
}

export function validateActivation(email: string, code: string): FieldErrors {
  const errors: FieldErrors = {};
  const normalizedEmail = email.trim();
  if (!normalizedEmail) errors.email = 'Enter the email address used to register.';
  else if (normalizedEmail.length > 254 || !EMAIL_PATTERN.test(normalizedEmail)) errors.email = 'Enter a valid email address.';
  if (!code.trim()) errors.code = 'Enter the activation code from your email.';
  return errors;
}

export function validateLogin(values: LoginValues): FieldErrors {
  const errors: FieldErrors = {};
  const identifier = values.identifier.trim();
  if (!identifier) errors.identifier = 'Enter your email or phone number.';
  else if ((EMAIL_PATTERN.test(identifier) && identifier.length > 254) || (!EMAIL_PATTERN.test(identifier) && !E164_PATTERN.test(identifier))) {
    errors.identifier = 'Enter a valid email address or phone number in international format.';
  }
  if (!values.password) errors.password = 'Enter your password.';
  return errors;
}

export function getFieldErrors(error: unknown): FieldErrors {
  const fieldErrors = (error as HttpError)?.error?.fieldErrors;
  return Array.isArray(fieldErrors)
    ? Object.fromEntries(fieldErrors.map(({ field, message }) => [field, message]))
    : {};
}

export function getErrorMessage(error: unknown): string {
  const message = (error as HttpError)?.error?.message;
  return typeof message === 'string' && message ? message : 'We could not complete that request. Please try again.';
}
