import { normalizePhone, validateGoogleProfile } from '../../auth/hooks/authValidation';
import type { ProfileUpdate } from '../services/profileService';

export const AVATAR_MAX_BYTES = 5 * 1024 * 1024;
export const AVATAR_TYPES = ['image/jpeg', 'image/png', 'image/webp'] as const;

/* Same rules as registration (CP-REG-M03, M04): the editable fields are the ones Google sign-up asks for. */
export function validateProfile(input: ProfileUpdate): Record<string, string> {
  return validateGoogleProfile({ ...input, phone: normalizePhone(input.phone) });
}

/* Checked before upload, so a wrong file never leaves the browser (CP-PBI-024-AC02, AC03). */
export function checkAvatarFile(file: File): string | null {
  if (!(AVATAR_TYPES as readonly string[]).includes(file.type)) return 'Use a JPEG, PNG or WebP image.';
  if (file.size > AVATAR_MAX_BYTES) return 'Avatar is larger than 5 MB. Choose a smaller image.';
  return null;
}
