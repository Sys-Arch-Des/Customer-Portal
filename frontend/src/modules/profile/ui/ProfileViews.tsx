import { useRef, type FormEvent, type KeyboardEvent, type PointerEvent, type ReactNode } from 'react';
import { useSelect } from '../../../headless/select/useSelect';
import { useTextField } from '../../../headless/text-field/useTextField';
import { Action, ActionLink, Details, Notice } from '../../bookings/ui/BookingParts';
import { cropSquare, MAX_ZOOM, moveCrop, zoomCrop, type Crop, type Photo } from '../hooks/avatarCrop';
import { initials, longDate, profileCountries, residence } from '../hooks/profileFormat';
import { AVATAR_TYPES, NAME_MAX_LENGTH } from '../hooks/profileValidation';
import type { useAvatar } from '../hooks/useAvatar';
import type { useProfileForm } from '../hooks/useProfile';
import type { CustomerProfile } from '../services/profileService';
import './profile.css';

function Intro({ title, children }: { title: string; children: ReactNode }) {
  return <header className="stay-intro bk-intro"><h1>{title}</h1><p>{children}</p></header>;
}

function Avatar({ profile, children }: { profile: CustomerProfile; children?: ReactNode }) {
  return (
    <div className="pf-avatar">
      {profile.avatarUrl
        ? <img src={profile.avatarUrl} alt="Your profile photo" width={62} height={62} />
        : <span className="pf-initials" aria-hidden="true">{initials(profile)}</span>}
      <strong>{profile.displayName ?? profile.email}</strong>
      {children && <small>{children}</small>}
    </div>
  );
}

// "My profile": read-only.
export function ProfileView({ profile, saved }: { profile: CustomerProfile; saved?: string }) {
  return (
    <>
      <Intro title="My profile">Manage your contact details and profile photo.</Intro>
      {saved && <p className="pf-saved" role="status">{saved}</p>}
      <div className="bk-columns">
        <Details title="Personal information" rows={[
          ['Name', profile.displayName ?? 'Not added'],
          ['Email', profile.email],
          ['Phone', profile.phone],
          ['Country of residence', residence(profile.countryOfResidence)],
          ['Date of birth', longDate(profile.birthday)],
        ]}>
          <div className="pf-edit"><ActionLink to="/profile/edit" primary>Edit profile</ActionLink></div>
        </Details>
        <div className="pf-aside">
          <Avatar profile={profile}>
            {!profile.avatarUrl && 'Your initials are used until you add a profile photo.'}
          </Avatar>
          <ActionLink to="/profile/photo">Change photo</ActionLink>
          <ActionLink to="/reviews/me">My reviews</ActionLink>
        </div>
      </div>
    </>
  );
}

function Field({ id, label, error, children }: { id: string; label: string; error?: string; children: ReactNode }) {
  return (
    <div className="bk-field">
      <label htmlFor={id}>{label}</label>
      {children}
      {error && <p className="bk-field-error" id={id + '-error'}>{error}</p>}
    </div>
  );
}

function TextField({ id, label, value, error, disabled, onChange, type, maxLength, placeholder, autoComplete }: {
  id: string;
  label: string;
  value: string;
  error?: string;
  disabled: boolean;
  onChange: (value: string) => void;
  type?: 'text' | 'tel' | 'date';
  maxLength?: number;
  placeholder?: string;
  autoComplete: string;
}) {
  const field = useTextField({ id, value, disabled, maxLength, type, onValueChange: onChange });
  return (
    <Field id={id} label={label} error={error}>
      <input id={id} className="pf-input" type={field.type} value={field.value} disabled={field.disabled}
        maxLength={field.maxLength} placeholder={placeholder} autoComplete={autoComplete}
        onChange={field.onChange} onBlur={field.onBlur}
        aria-invalid={Boolean(error)} aria-describedby={error ? id + '-error' : undefined} />
    </Field>
  );
}

// "Edit profile". The email is shown but cannot be changed.
export function EditProfile({ profile, form }: {
  profile: CustomerProfile;
  form: ReturnType<typeof useProfileForm>;
}) {
  const { draft, edit, errors, problem, saving, save } = form;
  const residenceCountries = profileCountries(profile.countryOfResidence);
  const country = useSelect({
    value: draft.countryOfResidence, options: residenceCountries, allowEmpty: false, disabled: saving,
    onValueChange: value => edit('countryOfResidence', value),
  });
  const field = (name: 'displayName' | 'phone' | 'birthday' | 'passportNumber') => ({
    id: name, value: draft[name], error: errors[name], disabled: saving, onChange: (value: string) => edit(name, value),
  });

  if (form.confirming) {
    return (
      <>
        <Intro title={form.moving ? 'Move your account?' : 'Change your country?'}>
          You changed your country of residence.
        </Intro>
        <Details title="Review your change" rows={[
          ['From', residence(profile.countryOfResidence)], ['To', residence(draft.countryOfResidence)],
        ]} />
        <Notice title={form.moving ? 'Your account region will change' : 'Your account region will stay the same'}
          tone="warning" actions={<>
            <Action primary loading={saving} onPress={() => void save()}>
              {saving ? 'Saving…' : form.moving ? 'Confirm move' : 'Confirm change'}
            </Action>
            {!saving && <Action onPress={form.keepEditing}>Keep editing</Action>}
          </>}>
          {form.moving ? 'We’ll move your profile to the new region. Keep this page open while we save your changes.'
            : 'We’ll save your new country of residence with the rest of your changes.'}
        </Notice>
      </>
    );
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    void save();
  }

  return (
    <>
      <Intro title="Edit profile">Update your personal and contact information.</Intro>
      <Details title="Account email" rows={[['Email', profile.email]]}>
        {profile.signInMethod === 'GOOGLE' && (
          <p className="pf-google">You sign in with Google. This account has no RoomScanner password.</p>
        )}
      </Details>
      <form className="bk-form pf-form" onSubmit={submit} noValidate>
        <h2>Edit contact details</h2>
        <div className="pf-fields">
          <div className="pf-name">
            <TextField {...field('displayName')} label="Name (optional)" autoComplete="name"
              maxLength={NAME_MAX_LENGTH} />
          </div>
          <TextField {...field('phone')} label="Phone" type="tel" autoComplete="tel" />
          <Field id="countryOfResidence" label="Country of residence" error={errors.countryOfResidence}>
            <div className={'bk-select' + (errors.countryOfResidence ? ' bk-select--error' : '')}>
              <select id="countryOfResidence" value={country.value} disabled={country.disabled}
                onChange={country.onChange} onBlur={country.onBlur} autoComplete="country"
                aria-invalid={Boolean(errors.countryOfResidence)}
                aria-describedby={errors.countryOfResidence ? 'countryOfResidence-error' : undefined}>
                {residenceCountries.map(({ value, label }) => <option key={value} value={value}>{label}</option>)}
              </select>
            </div>
          </Field>
          <TextField {...field('birthday')} label="Date of birth" type="date" autoComplete="bday" />
          <TextField {...field('passportNumber')} label="Passport number (optional)" autoComplete="off"
            placeholder="Leave empty to keep the saved number" />
        </div>
        {problem && <div className="bk-problem" role="alert">{problem}</div>}
        <div className="bk-actions bk-actions--form">
          <Action type="submit" primary loading={saving}>{saving ? 'Saving…' : 'Save changes'}</Action>
          {!saving && <ActionLink to="/profile">Cancel</ActionLink>}
        </div>
      </form>
      <Notice title="Country of residence">
        Changing your country updates which region is used for your account.
      </Notice>
    </>
  );
}

const ARROWS: Record<string, [number, number]> = {
  ArrowLeft: [-0.05, 0], ArrowRight: [0.05, 0], ArrowUp: [0, -0.05], ArrowDown: [0, 0.05],
};

// The square is fixed. The photo moves under it with a mouse, a finger or the arrow keys.
function CropPreview({ photo, crop, disabled, onChange }: {
  photo: Photo;
  crop: Crop;
  disabled: boolean;
  onChange: (crop: Crop) => void;
}) {
  const { left, top, side } = cropSquare(photo, crop);
  const from = useRef<{ x: number; y: number; crop: Crop } | null>(null);

  function start(event: PointerEvent<HTMLDivElement>) {
    if (disabled) return;
    event.currentTarget.setPointerCapture(event.pointerId);
    from.current = { x: event.clientX, y: event.clientY, crop };
  }

  function drag(event: PointerEvent<HTMLDivElement>) {
    if (!from.current) return;
    const size = event.currentTarget.clientWidth;
    onChange(moveCrop(photo, from.current.crop, (event.clientX - from.current.x) / size,
      (event.clientY - from.current.y) / size));
  }

  function press(event: KeyboardEvent<HTMLDivElement>) {
    const step = ARROWS[event.key];
    if (!step || disabled) return;
    event.preventDefault();
    onChange(moveCrop(photo, crop, ...step));
  }

  const stop = () => { from.current = null; };
  return (
    <div className="pf-crop">
      <div className="pf-square" role="group" tabIndex={0} aria-label="Square crop" aria-describedby="crop-help"
        onPointerDown={start} onPointerMove={drag} onPointerUp={stop} onPointerCancel={stop} onKeyDown={press}>
        <img src={photo.url} alt="Preview of your new profile photo" draggable={false} style={{
          width: photo.width / side * 100 + '%', height: photo.height / side * 100 + '%',
          left: -left / side * 100 + '%', top: -top / side * 100 + '%',
        }} />
      </div>
      <div>
        <p id="crop-help">Drag the photo or use the arrow keys to position it.</p>
        <label htmlFor="zoom">Zoom</label>
        <input id="zoom" type="range" min={1} max={MAX_ZOOM} step={0.05} value={crop.zoom} disabled={disabled}
          onChange={event => onChange(zoomCrop(crop, Number(event.currentTarget.value)))} />
      </div>
    </div>
  );
}

// "Change profile photo", with its error state.
export function ChangePhoto({ profile, avatar }: { profile: CustomerProfile; avatar: ReturnType<typeof useAvatar> }) {
  const { fileName, photo, crop, setCrop, rejected, problem, progress, choose, save } = avatar;
  const input = useRef<HTMLInputElement>(null);
  const uploading = progress !== null;
  return (
    <>
      <Intro title="Change profile photo">
        {rejected ? 'Choose a different file and try again.' : 'Choose a square crop before saving.'}
      </Intro>
      {!rejected && <Avatar profile={profile}>Current profile photo preview</Avatar>}
      <section className="bk-form pf-upload">
        <h2>Upload a photo</h2>
        {!rejected && (
          <p className="bk-help">
            Use a supported image file of up to 5 MB. We save a 256 × 256 px profile photo.
          </p>
        )}
        <Field id="photo" label="Image file" error={rejected}>
          <div className={'pf-file' + (rejected ? ' pf-file--error' : '')}>
            <span aria-hidden="true">{fileName || 'Choose an image'}</span>
            <input ref={input} id="photo" type="file" accept={AVATAR_TYPES.join(',')} disabled={uploading}
              aria-invalid={Boolean(rejected)} aria-describedby={rejected ? 'photo-error' : undefined}
              onChange={event => {
                const file = event.currentTarget.files?.[0];
                event.currentTarget.value = ''; // choosing the same file again still triggers a change
                if (file) void choose(file);
              }} />
          </div>
        </Field>
        {photo && <CropPreview photo={photo} crop={crop} disabled={uploading} onChange={setCrop} />}
        {uploading && (
          <p className="pf-progress" role="status">
            Saving your photo… <progress max={100} value={progress} aria-label="Upload progress" />
          </p>
        )}
        {problem && <div className="bk-problem" role="alert">{problem}</div>}
        <div className="bk-actions bk-actions--form">
          {rejected
            ? <Action primary onPress={() => input.current?.click()}>Choose another image</Action>
            : <Action primary loading={uploading} onPress={() => void save()}>Save photo</Action>}
          {!uploading && <ActionLink to="/profile">Cancel</ActionLink>}
        </div>
      </section>
    </>
  );
}
