import { residenceCountries } from '../../auth/hooks/authValidation';
import type { CustomerProfile } from '../services/profileService';

// The first letters of the first and last word of the name. Without a name, the first letter of the email.
export function initials({ displayName, email }: Pick<CustomerProfile, 'displayName' | 'email'>) {
  const words = displayName?.trim().split(/\s+/).filter(Boolean) ?? [];
  const parts = words.length > 1 ? [words[0], words[words.length - 1]] : words.length ? words : [email];
  return parts.map(part => ([...part][0] ?? '').toUpperCase()).join('');
}

// "2000-06-15" becomes "15 June 2000".
export function longDate(date: string) {
  return new Intl.DateTimeFormat('en-GB', { dateStyle: 'long', timeZone: 'UTC' }).format(new Date(date));
}

// Only an existing Thai resident can keep this value while editing other fields.
export function profileCountries(savedCountry: string) {
  return savedCountry === 'TH'
    ? [...residenceCountries, { value: 'TH', label: 'Thailand (current)' }]
    : residenceCountries;
}

export function residence(code: string) {
  if (code === 'TH') return 'Thailand';
  return residenceCountries.find(({ value }) => value === code)?.label ?? code;
}
