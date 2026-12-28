import type { ChangeEvent, FormEvent } from 'react';
import { Link } from 'react-router-dom';
import { useButton } from '../../../headless/button/useButton';
import { useSelect } from '../../../headless/select/useSelect';
import { residenceCountries } from '../../auth/hooks/authValidation';
import { AVATAR_TYPES } from '../hooks/profileValidation';
import { useProfile, type ProfileDraft } from '../hooks/useProfile';
import './profile.css';

const fields = [
  { name: 'phone', label: 'Phone', type: 'tel', autoComplete: 'tel', placeholder: '+84 912 345 678' },
  { name: 'birthday', label: 'Birthday', type: 'date', autoComplete: 'bday', placeholder: undefined },
  { name: 'passportNumber', label: 'Passport number (optional)', type: 'text', autoComplete: 'off',
    placeholder: undefined },
] as const;

/** CP-UI-12 Profile and avatar (CP-PROFILE-S01, M01, U01, U02). */
export function ProfileForm() {
  const {
    profile, draft, loadError, load, edit, changed, movesAccount,
    save, saving, saved, fieldErrors, formError, avatar, uploadAvatar,
  } = useProfile();
  const country = useSelect({
    value: draft?.countryOfResidence ?? '',
    options: residenceCountries,
    onValueChange: (value) => edit('countryOfResidence', value),
    required: true,
    disabled: saving,
  });
  const saveButton = useButton({ type: 'submit', disabled: !changed, loading: saving });

  if (loadError) {
    return (
      <section className="profile" role="alert">
        <p>{loadError}</p>
        <button type="button" onClick={() => void load()}>Retry</button>
      </section>
    );
  }
  if (!profile || !draft) {
    return <section className="profile profile--loading" aria-busy="true">Loading your profile…</section>;
  }

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    void save();
  }

  function handleAvatar(event: ChangeEvent<HTMLInputElement>) {
    const file = event.currentTarget.files?.[0];
    event.currentTarget.value = '';   // choosing the same file again still triggers a change
    if (file) void uploadAvatar(file);
  }

  const uploading = avatar.status === 'uploading';

  return (
    <section className="profile">
      <header className="profile__header">
        <Link to="/">← Home</Link>
        <h1>My profile</h1>
      </header>

      <div className="profile__layout">
        <div className="profile__avatar">
          {profile.avatarUrl
            ? <img src={profile.avatarUrl} alt="Your avatar" width={256} height={256} />
            : <div className="profile__avatar-empty" aria-hidden="true">{profile.email[0]?.toUpperCase()}</div>}
          <label className="profile__upload">
            {uploading ? 'Uploading…' : 'Upload new photo'}
            <input type="file" accept={AVATAR_TYPES.join(',')} onChange={handleAvatar} disabled={uploading} />
          </label>
          <p className="profile__hint">JPEG, PNG or WebP, up to 5 MB. Resized to 256 × 256 and compressed automatically.</p>
          {uploading && (
            <div role="status">
              <p>Uploading avatar… {avatar.percent}%</p>
              <progress max={100} value={avatar.percent} />
            </div>
          )}
          {avatar.status === 'error' && <p className="profile__error" role="alert">{avatar.message}</p>}
        </div>

        <form className="profile__form" onSubmit={handleSubmit} noValidate>
          {profile.signInMethod === 'GOOGLE' && (
            <p className="profile__notice">
              Signed in with Google. This account has no local password; the email is managed by Google.
            </p>
          )}

          <div>
            <label htmlFor="email">Email</label>
            <input id="email" type="email" value={profile.email} readOnly />
          </div>

          {fields.map(({ name, label, type, autoComplete, placeholder }) => {
            const error = fieldErrors[name];
            const hint = name === 'passportNumber' ? 'passport-hint' : undefined;
            return (
              <div key={name}>
                <label htmlFor={name}>{label}</label>
                <input
                  id={name}
                  name={name}
                  type={type}
                  autoComplete={autoComplete}
                  placeholder={placeholder}
                  value={draft[name as keyof ProfileDraft]}
                  onChange={(event) => edit(name, event.currentTarget.value)}
                  disabled={saving}
                  aria-invalid={Boolean(error)}
                  aria-describedby={[error && name + '-error', hint].filter(Boolean).join(' ') || undefined}
                />
                {hint && <p id={hint} className="profile__hint">Leave empty to keep the saved number.</p>}
                {error && <p className="profile__error" id={name + '-error'}>{error}</p>}
              </div>
            );
          })}

          <div>
            <label htmlFor="countryOfResidence">Country of residence</label>
            <select id="countryOfResidence" {...country}>
              {residenceCountries.map(({ value, label }) => <option key={value} value={value}>{label}</option>)}
            </select>
            {(fieldErrors.countryOfResidence ?? country.error) && (
              <p className="profile__error">{fieldErrors.countryOfResidence ?? country.error}</p>
            )}
          </div>

          {movesAccount && (
            <p className="profile__notice">
              Changing the country moves your account to another data shard. You stay signed in and nothing else changes.
            </p>
          )}

          {formError && <p className="profile__error" role="alert">{formError}</p>}
          {saved && <p className="profile__saved" role="status">Your changes are saved.</p>}

          <button className="profile__save" {...saveButton}>{saving ? 'Saving…' : 'Save changes'}</button>
        </form>
      </div>
    </section>
  );
}
