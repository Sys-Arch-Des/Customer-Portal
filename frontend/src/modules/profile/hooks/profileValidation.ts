import { normalizePhone, validateGoogleProfile } from '../../auth/hooks/authValidation';
import type { ProfileUpdate } from '../services/profileService';

export const AVATAR_MAX_BYTES = 5 * 1024 * 1024;
export const NAME_MAX_LENGTH = 100;
export const AVATAR_ERROR = 'Choose a supported image under 5 MB. PDF files are not supported.';
export const AVATAR_TYPES = ['image/jpeg', 'image/png', 'image/webp'] as const;

/* Same rules as registration (CP-REG-M03, M04): the editable fields are the ones Google sign-up asks for. */
export function validateProfile(input: ProfileUpdate, savedCountry?: string): Record<string, string> {
  const errors = validateGoogleProfile({ ...input, phone: normalizePhone(input.phone) });
  if (savedCountry === 'TH' && input.countryOfResidence === savedCountry) delete errors.countryOfResidence;
  if (input.displayName && input.displayName.length > NAME_MAX_LENGTH) {
    errors.displayName = `Name has at most ${NAME_MAX_LENGTH} characters.`;
  }
  return errors;
}

/* Checked before upload, so a wrong file never leaves the browser (CP-PBI-024-AC02, AC03). */
export function checkAvatarFile(file: File): string | null {
  const supported = (AVATAR_TYPES as readonly string[]).includes(file.type) && file.size <= AVATAR_MAX_BYTES;
  return supported ? null : AVATAR_ERROR;
}
