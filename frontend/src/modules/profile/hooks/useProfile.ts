import { useCallback, useEffect, useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { profileService, type CustomerProfile, type ProfileUpdate } from '../services/profileService';
import { checkAvatarFile, validateProfile } from './profileValidation';

export interface ProfileDraft {
  phone: string;
  countryOfResidence: string;
  birthday: string;
  passportNumber: string;
}

type AvatarState =
  | { status: 'idle' }
  | { status: 'uploading'; percent: number }
  | { status: 'error'; message: string };

function draftOf(profile: CustomerProfile): ProfileDraft {
  // HTTP-07 never returns the passport number, so an empty field means "keep the saved one"
  return { phone: profile.phone, countryOfResidence: profile.countryOfResidence, birthday: profile.birthday, passportNumber: '' };
}

/* Profile state and service calls for CP-UI-12. The UI only renders what this hook returns. */
export function useProfile() {
  const [profile, setProfile] = useState<CustomerProfile | null>(null);
  const [draft, setDraft] = useState<ProfileDraft | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [formError, setFormError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [saved, setSaved] = useState(false);
  const [avatar, setAvatar] = useState<AvatarState>({ status: 'idle' });

  const load = useCallback(async () => {
    setLoadError(null);
    try {
      const loaded = await profileService.get();
      setProfile(loaded);
      setDraft(draftOf(loaded));
    } catch {
      setLoadError('Could not load your profile. Retry');
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  const edit = useCallback((field: keyof ProfileDraft, value: string) => {
    setDraft((current) => (current ? { ...current, [field]: value } : current));
    setSaved(false);
  }, []);

  const changed = Boolean(profile && draft && (
    draft.phone !== profile.phone
    || draft.countryOfResidence !== profile.countryOfResidence
    || draft.birthday !== profile.birthday
    || draft.passportNumber.trim() !== ''));
  // CP-UI-12 item 7: the country is the shard key, so a new country moves the account
  const movesAccount = Boolean(profile && draft && draft.countryOfResidence !== profile.countryOfResidence);

  const save = useCallback(async () => {
    if (!draft || saving) return;
    const input: ProfileUpdate = {
      phone: draft.phone.trim(),
      countryOfResidence: draft.countryOfResidence,
      birthday: draft.birthday,
      ...(draft.passportNumber.trim() ? { passportNumber: draft.passportNumber.trim() } : {}),
    };
    const errors = validateProfile(input);
    setFieldErrors(errors);
    setFormError(null);
    if (Object.keys(errors).length > 0) return;

    setSaving(true);
    try {
      const updated = await profileService.update(input);
      setProfile(updated);
      setDraft(draftOf(updated));
      setSaved(true);
    } catch (cause) {
      if (cause instanceof HttpError && cause.error.fieldErrors?.length) {
        setFieldErrors(Object.fromEntries(cause.error.fieldErrors.map((error) => [error.field, error.message])));
      } else {
        setFormError('Could not save your changes. Retry');
      }
    } finally {
      setSaving(false);
    }
  }, [draft, saving]);

  const uploadAvatar = useCallback(async (file: File) => {
    const problem = checkAvatarFile(file);
    if (problem) {
      setAvatar({ status: 'error', message: problem });   // the old avatar stays
      return;
    }
    setAvatar({ status: 'uploading', percent: 0 });
    try {
      const signed = await profileService.getAvatarSignature();
      const uploaded = await profileService.uploadToCloudinary(signed, file,
        (percent) => setAvatar({ status: 'uploading', percent }));
      const updated = await profileService.saveAvatar(uploaded);
      setProfile(updated);
      setAvatar({ status: 'idle' });
    } catch {
      setAvatar({ status: 'error', message: 'Upload failed. Try again' });
    }
  }, []);

  return {
    profile, draft, loadError, load, edit, changed, movesAccount,
    save, saving, saved, fieldErrors, formError, avatar, uploadAvatar,
  };
}