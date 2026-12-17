import { useState, type FormEvent } from 'react';
import { Link, Navigate } from 'react-router-dom';
import { useSelect } from '../../../headless/select/useSelect';
import { useSession } from '../../../state/session/useSession';
import { residenceCountries } from '../hooks/authValidation';
import { useGoogleSignIn } from '../hooks/useGoogleSignIn';
import { AuthScreen } from './AuthScreen';

export function GoogleCallback() {
  const { isAuthenticated } = useSession();
  const { step, completeProfile, isSubmitting, fieldErrors, formError } = useGoogleSignIn();
  const [country, setCountry] = useState('');
  const select = useSelect({
    value: country,
    options: residenceCountries,
    onValueChange: setCountry,
    required: true,
    disabled: isSubmitting,
  });
  const countryError = fieldErrors.countryOfResidence ?? select.error;

  if (isAuthenticated) return <Navigate to="/" replace />;

  if (step.kind === 'exchanging') {
    return (
      <AuthScreen title="Signing in with Google" description="Checking your Google account." accountAction="register">
        <p className="rs-auth__message" role="status">One moment…</p>
      </AuthScreen>
    );
  }

  if (step.kind === 'failed') {
    return (
      <AuthScreen title="Google sign-in failed" description="Your RoomScanner account is unchanged." accountAction="register">
        <section className="rs-auth__message rs-auth__message--error" role="alert">
          <h2>We couldn’t sign you in</h2>
          <p>{step.message}</p>
          <Link className="rs-auth__secondary" to="/login">Back to sign in</Link>
        </section>
      </AuthScreen>
    );
  }

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    void completeProfile({
      phone: String(form.get('phone') ?? '').trim(),
      countryOfResidence: country,
      birthday: String(form.get('birthday') ?? ''),
      passportNumber: String(form.get('passportNumber') ?? '').trim() || undefined,
    });
  }

  function fieldProps(name: 'phone' | 'birthday' | 'passportNumber', required = true) {
    const error = fieldErrors[name];
    return {
      id: name, name, required, disabled: isSubmitting,
      'aria-invalid': Boolean(error),
      'aria-describedby': error ? name + '-error' : undefined,
    };
  }

  return (
    <AuthScreen
      title="Complete your details"
      description="Google shared your name and email. Add the details RoomScanner still needs."
    >
      <form className="auth-form" onSubmit={handleSubmit} noValidate>
        <section className="rs-auth__message" aria-label="Google account">
          <h2>Signed in with Google</h2>
          <p>{step.registration.displayName ? `${step.registration.displayName} · ` : ''}{step.registration.email}</p>
          <p className="rs-auth__hint">Your RoomScanner account uses Google to sign in, so it has no password.</p>
        </section>
        <h2>Your details</h2>
        <p className="rs-auth__hint">Use your international dialing code for the phone number.</p>
        <div className="rs-auth__fields rs-auth__fields--pairs">
          <div>
            <label htmlFor="phone">Phone</label>
            <input {...fieldProps('phone')} type="tel" autoComplete="tel" />
            {fieldErrors.phone && <p className="rs-auth__field-error" id="phone-error">{fieldErrors.phone}</p>}
          </div>
          <div>
            <label htmlFor="countryOfResidence">Country of residence</label>
            <select
              id="countryOfResidence"
              name="countryOfResidence"
              value={select.value}
              onChange={select.onChange}
              onBlur={select.onBlur}
              required={select.required}
              disabled={select.disabled}
              aria-invalid={Boolean(countryError)}
              aria-describedby={countryError ? 'country-error' : undefined}
            >
              <option value="">Choose a country</option>
              {residenceCountries.map(({ value, label }) => (
                <option key={value} value={value}>{label}</option>
              ))}
            </select>
            {countryError && <p className="rs-auth__field-error" id="country-error">{countryError}</p>}
          </div>
          <div>
            <label htmlFor="birthday">Date of birth</label>
            <input {...fieldProps('birthday')} type="date" autoComplete="bday" />
            {fieldErrors.birthday && <p className="rs-auth__field-error" id="birthday-error">{fieldErrors.birthday}</p>}
          </div>
          <div>
            <label htmlFor="passportNumber">Passport number (optional)</label>
            <input {...fieldProps('passportNumber', false)} type="text" autoComplete="off" />
            {fieldErrors.passportNumber && (
              <p className="rs-auth__field-error" id="passportNumber-error">{fieldErrors.passportNumber}</p>
            )}
          </div>
        </div>
        {formError && <p className="rs-auth__message rs-auth__message--error" role="alert">{formError}</p>}
        <div className="rs-auth__form-actions rs-auth__form-actions--stack-mobile">
          <button type="submit" disabled={isSubmitting}>{isSubmitting ? 'Saving…' : 'Save and continue'}</button>
          <Link className="rs-auth__secondary" to="/login">Cancel</Link>
        </div>
      </form>
    </AuthScreen>
  );
}
