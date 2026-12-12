import { useState, type FormEvent } from 'react';
import { Link } from 'react-router-dom';
import { useSelect } from '../../../headless/select/useSelect';
import { passwordHint, residenceCountries } from '../hooks/authValidation';
import { useRegister } from '../hooks/useRegister';
import { AuthScreen } from './AuthScreen';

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
  const { submit, isSubmitting, fieldErrors, formError, existingAccount, activationEmailSent } = useRegister();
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

  if (activationEmailSent !== null) {
    return (
      <AuthScreen
        title={activationEmailSent ? 'Check your email' : 'Account created'}
        description={activationEmailSent ? 'We sent you an activation link.' : 'The activation email was not sent.'}
      >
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

  function renderField({ name, label, type, autoComplete, required }: {
    name: string;
    label: string;
    type: string;
    autoComplete: string;
    required: boolean;
  }) {
    const error = fieldErrors[name];
    const errorId = name + '-error';
    return (
      <div key={name}>
        <label htmlFor={name}>{label}</label>
        <input
          id={name}
          name={name}
          type={type}
          required={required}
          autoComplete={autoComplete}
          disabled={isSubmitting}
          aria-invalid={Boolean(error)}
          aria-describedby={error ? errorId : undefined}
        />
        {error && <p className="rs-auth__field-error" id={errorId}>{error}</p>}
      </div>
    );
  }

  const hasFieldErrors = Object.keys(fieldErrors).length > 0;
  const heading = existingAccount ? 'This account already exists'
    : hasFieldErrors ? 'Check your account details' : 'Create an account';
  const description = existingAccount ? 'Sign in to your existing account or update your contact details.'
    : hasFieldErrors ? 'Update the highlighted fields, then submit the form again.'
      : 'Book rooms and manage your stays with RoomScanner.';

  return (
    <AuthScreen title={heading} description={description}>
      <form className="auth-form" onSubmit={handleSubmit} noValidate>
        <div>
          <h2>Your details</h2>
          <p className="rs-auth__hint">{passwordHint} Use your international dialing code for the phone number.</p>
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
        <div className="rs-auth__form-actions">
          <button type="submit" disabled={isSubmitting}>
            {isSubmitting ? 'Creating account…' : hasFieldErrors ? 'Fix details' : 'Create account'}
          </button>
          <Link className="rs-auth__secondary" to="/login">Sign in</Link>
        </div>
      </form>
    </AuthScreen>
  );
}
