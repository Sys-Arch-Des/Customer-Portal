import { describe, expect, it } from 'vitest';
import { AVATAR_ERROR, checkAvatarFile, validateProfile } from './profileValidation';

function file(type: string, bytes: number) {
  return new File([new Uint8Array(bytes)], 'avatar', { type });
}

describe('checkAvatarFile', () => {
  it('accepts a JPEG, PNG or WebP image up to 5 MB', () => {
    expect(checkAvatarFile(file('image/jpeg', 5 * 1024 * 1024))).toBeNull();
    expect(checkAvatarFile(file('image/png', 1000))).toBeNull();
    expect(checkAvatarFile(file('image/webp', 1000))).toBeNull();
  });

  it('rejects a PDF', () => {
    expect(checkAvatarFile(file('application/pdf', 1000))).toBe(AVATAR_ERROR);
  });

  it('rejects a file larger than 5 MB', () => {
    expect(checkAvatarFile(file('image/jpeg', 5 * 1024 * 1024 + 1))).toBe(AVATAR_ERROR);
  });
});

describe('validateProfile', () => {
  it('accepts the registration formats', () => {
    expect(validateProfile({ phone: '+84 987 654 321', countryOfResidence: 'VN', birthday: '1999-03-14' })).toEqual({});
  });

  it('accepts no name and rejects one longer than 100 characters', () => {
    const profile = { phone: '+84987654321', countryOfResidence: 'VN', birthday: '1999-03-14' };
    expect(validateProfile({ ...profile, displayName: '' })).toEqual({});
    expect(validateProfile({ ...profile, displayName: 'a'.repeat(101) })).toHaveProperty('displayName');
  });

  it('rejects 13 digits after the dialing code (CP-PBI-023-AC03)', () => {
    expect(validateProfile({ phone: '+841234567890123', countryOfResidence: 'VN', birthday: '1999-03-14' }))
      .toHaveProperty('phone');
  });
});
