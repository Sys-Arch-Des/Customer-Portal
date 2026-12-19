import { useState, type FormEvent } from 'react';
import { Link } from 'react-router-dom';
import { useSelect } from '../../../headless/select/useSelect';
import { getActivationSupportUrl } from '../../../shared/config/activationSupport';
import { passwordHint, residenceCountries } from '../hooks/authValidation';
import { useRegister } from '../hooks/useRegister';
import { AuthPasswordInput } from './AuthPasswordInput';
import { AuthScreen } from './AuthScreen';
import { GoogleSignInButton } from './GoogleSignInButton';

const contactFields = [
  { name: 'email', label: 'Email', type: 'email', autoComplete: 'email' },
  { name: 'phone', label: 'Phone', type: 'tel', autoComplete: 'tel' },
] as const;

const accountFields = [
  { name: 'birthday', label: 'Date of birth', type: 'date', required: true, autoComplete: 'bday' },
  { name: 'password', label: 'Password', type: 'password', required: true, autoComplete: 'new-password' },
  { name: 'repeatPassword', label: 'Repeat password', type: 'password', required: true, autoComplete: 'new-password' },
  { name: 'passportNumber', label: 'Passport number (optional)', type: 'text', required: false, autoComplete: 'off' },
] as const;

export function RegisterForm() {
  const [country, setCountry] = useState('');
  const { submit, isSubmitting, fieldErrors, formError, conflictField, draft, editContactDetails, registration } = useRegister();
  const select = useSelect({
    value: country,
    options: residenceCountries,
    onValueChange: setCountry,
    required: true,
    disabled: isSubmitting,
  });
  const countryError = fieldErrors.countryOfResidence ?? select.error;

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const read = (name: string) => String(form.get(name) ?? '');

    void submit({
      email: read('email').trim(),
      phone: read('phone').trim(),
      birthday: read('birthday'),
      password: read('password'),
      countryOfResidence: country,
      passportNumber: read('passportNumber').trim() || undefined,
    }, read('repeatPassword'));
  }

  if (registration?.activationEmailSent) {
    return (
      <AuthScreen title="Check your email" description={`We sent an activation link to ${registration.email}.`}>
        <section className="rs-auth__message" role="status">
          <h2>Activate your account</h2>
          <p>Open the link in your inbox before signing in. Check your spam folder if it doesn’t arrive.</p>
          <div className="rs-auth__form-actions">
            <Link className="rs-auth__secondary" to="/login">Back to sign in</Link>
            <Link to="/activate">Enter an activation code</Link>
          </div>
        </section>
      </AuthScreen>
    );
  }

  if (registration) {
    const activationSupportUrl = getActivationSupportUrl();
    return (
      <AuthScreen title="Your account is pending activation" description="We couldn’t send the activation email.">
        <section className="rs-auth__message rs-auth__message--warning" role="status">
          <h2>{activationSupportUrl ? 'Get a new activation link' : 'Activation still required'}</h2>
          <p>
            {activationSupportUrl
              ? 'Contact RoomScanner support and have your sign-up email ready.'
              : 'Your account is already registered and still needs to be activated.'}
            {' Once your account is active, you can sign in.'}
          </p>
          <div className="rs-auth__form-actions">
            {activationSupportUrl && (
              <a className="rs-auth__primary" href={activationSupportUrl}>Contact RoomScanner support</a>
            )}
            <Link className="rs-auth__secondary" to="/login">Back to sign in</Link>
          </div>
        </section>
      </AuthScreen>
    );
  }

  if (conflictField) {
    return (
      <AuthScreen title="This account already exists" description="An account already uses the details you entered.">
        <section className="rs-auth__message rs-auth__message--error" role="alert">
          <h2>{conflictField === 'email' ? 'Email address already in use' : 'Phone number already in use'}</h2>
          <p>Sign in to your existing account or register with different contact details.</p>
          <div className="rs-auth__form-actions">
            <Link className="rs-auth__primary" to="/login">Sign in</Link>
            <button className="rs-auth__secondary" type="button" onClick={editContactDetails}>
              Edit registration
            </button>
          </div>
        </section>
      </AuthScreen>
    );
  }

  function renderField({ name, label, type, autoComplete, required }: {
    name: string;
    label: string;
    type: string;
    autoComplete: string;
    required: boolean;
  }) {
    const error = fieldErrors[name];
    const errorId = name + '-error';
    const props = {
      id: name, name, required, autoComplete, disabled: isSubmitting,
      defaultValue: name === 'email' || name === 'phone' || name === 'birthday' ? draft?.[name] : undefined,
      autoFocus: name === draft?.focus,
      placeholder: name === 'phone' ? '+84 912 345 678' : undefined,
      'aria-invalid': Boolean(error),
      'aria-describedby': error ? errorId : undefined,
    };
    return (
      <div key={name}>
        <label htmlFor={name}>{label}</label>
        {type === 'password' ? <AuthPasswordInput {...props} /> : <input {...props} type={type} />}
        {error && <p className="rs-auth__field-error" id={errorId}>{error}</p>}
      </div>
    );
  }

  const hasFieldErrors = Object.keys(fieldErrors).length > 0;
  const heading = hasFieldErrors ? 'Check your account details' : 'Create an account';
  const description = hasFieldErrors ? 'Update the highlighted fields, then submit the form again.'
    : 'Book rooms and manage your stays with RoomScanner.';

  return (
    <AuthScreen title={heading} description={description}>
      <form className="auth-form" onSubmit={handleSubmit} noValidate>
        <div>
          <h2>Your details</h2>
          {!hasFieldErrors && (
            <p className="rs-auth__hint">
              <span>{passwordHint}</span>
              <span>Use your international dialing code for the phone number.</span>
            </p>
          )}
        </div>
        <div className="rs-auth__fields rs-auth__fields--pairs">
          {contactFields.map((field) => renderField({ ...field, required: true }))}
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
          {accountFields.map(renderField)}
        </div>
        {formError && <p className="rs-auth__message rs-auth__message--error" role="alert">{formError}</p>}
        <div className="rs-auth__form-actions rs-auth__form-actions--stack-mobile">
          <button className={hasFieldErrors ? undefined : 'rs-auth__create-account'} type="submit" disabled={isSubmitting}>
            {isSubmitting ? 'Creating account…' : hasFieldErrors ? 'Fix details' : 'Create account'}
          </button>
          <Link className="rs-auth__secondary" to="/login">Sign in</Link>
        </div>
        <GoogleSignInButton disabled={isSubmitting} />
      </form>
    </AuthScreen>
  );
}
