import { useCallback, useEffect, useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { profileService, type CustomerProfile, type ProfileUpdate } from '../services/profileService';
import { residence } from './profileFormat';
import { validateProfile } from './profileValidation';

// The signed-in customer's profile (HTTP-07 GET).
export function useProfile() {
  const [profile, setProfile] = useState<CustomerProfile | null>(null);
  const [error, setError] = useState('');
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let left = false;
    profileService.get().then(loaded => {
      if (!left) setProfile(loaded);
    }).catch(() => {
      if (!left) setError('We couldn’t load your profile.');
    });
    return () => { left = true; };
  }, [attempt]);

  const retry = useCallback(() => {
    setError('');
    setAttempt(count => count + 1);
  }, []);
  return { profile, error, retry };
}

export type ProfileDraft = Required<ProfileUpdate>;

// The edit form. HTTP-07 never returns the passport number, so an empty field keeps the saved one.
export function useProfileForm(profile: CustomerProfile, onSaved: (message: string) => void) {
  const [draft, setDraft] = useState<ProfileDraft>({
    displayName: profile.displayName ?? '', phone: profile.phone, countryOfResidence: profile.countryOfResidence,
    birthday: profile.birthday, passportNumber: '',
  });
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [problem, setProblem] = useState('');
  const [saving, setSaving] = useState(false);

  const [confirming, setConfirming] = useState(false);
  const countryChanged = draft.countryOfResidence !== profile.countryOfResidence;
  // Existing Thai residents already use the US region's storage.
  const moving = countryChanged && !(profile.countryOfResidence === 'TH' && draft.countryOfResidence === 'US');

  const edit = (field: keyof ProfileDraft, value: string) => {
    setDraft(current => ({ ...current, [field]: value }));
    setErrors(({ [field]: _fixed, ...others }) => others);
  };

  async function save() {
    if (saving) return;
    const passportNumber = draft.passportNumber.trim();
    const input: ProfileUpdate = {
      displayName: draft.displayName.trim(), phone: draft.phone.trim(),
      countryOfResidence: draft.countryOfResidence, birthday: draft.birthday,
      ...(passportNumber && { passportNumber }),
    };
    const found = validateProfile(input, profile.countryOfResidence);
    setErrors(found);
    setProblem('');
    if (Object.keys(found).length > 0) return;

    if (countryChanged && !confirming) {
      setConfirming(true);
      return;
    }
    setSaving(true);
    try {
      await profileService.update(input);
      onSaved(moving ? `Account moved. Your account is now in the ${residence(input.countryOfResidence)} region.`
        : 'Your changes are saved.');
    } catch (cause) {
      const fields = cause instanceof HttpError ? cause.error.fieldErrors : undefined;
      if (fields?.length) setErrors(Object.fromEntries(fields.map(({ field, message }) => [field, message])));
      else setProblem('We couldn’t save your changes. Try again.');
      setConfirming(false);
      setSaving(false);
    }
  }

  return { draft, edit, errors, problem, saving, save, moving, confirming, keepEditing: () => setConfirming(false) };
}
