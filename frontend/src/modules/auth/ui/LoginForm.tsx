import type { FormEvent } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { useLogin } from '../hooks/useLogin';
import { AuthScreen } from './AuthScreen';

const fields = [
  { name: 'identifier', label: 'Email or phone', type: 'text', autoComplete: 'username' },
  { name: 'password', label: 'Password', type: 'password', autoComplete: 'current-password' },
] as const;

export function LoginForm() {
  const { submit, isSubmitting, fieldErrors, error, errorCode, sessionExpired } = useLogin();
  const navigate = useNavigate();
  const temporarilyLocked = errorCode === 'ACCOUNT_LOCKED';
  const unavailable = errorCode === 'SIGN_IN_UNAVAILABLE';
  const showExpiry = sessionExpired && !error;

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const signedIn = await submit({
      identifier: String(form.get('identifier') ?? '').trim(),
      password: String(form.get('password') ?? ''),
    });
    if (signedIn) navigate('/', { replace: true });
  }

  return (
    <AuthScreen
      title={temporarilyLocked ? 'Try signing in again later'
        : unavailable ? 'Sign-in is temporarily unavailable'
          : showExpiry ? 'Sign in to continue' : 'Welcome back'}
      description={temporarilyLocked ? 'Your account is temporarily locked after several unsuccessful attempts.'
        : showExpiry ? 'Your session has ended.' : 'Sign in with your email address or phone number.'}
      accountAction="register"
    >
      <form className="auth-form" onSubmit={handleSubmit} noValidate>
        {showExpiry && (
          <section className="rs-auth__message" role="status">
            <h2>Your session has expired</h2>
            <p>Sign in to access your account or return to <Link to="/">Find a stay</Link>.</p>
          </section>
        )}
        {error && (
          <div className="rs-auth__message rs-auth__message--error" role="alert">
            <h2>{temporarilyLocked ? 'Too many attempts' : 'Sign-in failed'}</h2>
            <p>{error}</p>
            {errorCode === 'ACCOUNT_NOT_ACTIVATED' && <Link to="/activate">Activate your account</Link>}
          </div>
        )}
        <h2>Sign in</h2>
        <div className="rs-auth__fields">
          {fields.map(({ name, label, type, autoComplete }) => (
            <div key={name}>
              <label htmlFor={name}>{label}</label>
              <input
                id={name}
                name={name}
                type={type}
                autoComplete={autoComplete}
                disabled={isSubmitting}
                required
                aria-invalid={Boolean(fieldErrors[name])}
                aria-describedby={fieldErrors[name] ? name + '-error' : undefined}
              />
              {fieldErrors[name] && (
                <p className="rs-auth__field-error" id={name + '-error'}>{fieldErrors[name]}</p>
              )}
            </div>
          ))}
        </div>
        <div className="rs-auth__form-actions">
          <button type="submit" disabled={isSubmitting}>
            {isSubmitting ? 'Signing in…' : error ? 'Try again' : 'Sign in'}
          </button>
          <Link className="rs-auth__secondary" to="/register">Create account</Link>
        </div>
      </form>
    </AuthScreen>
  );
}
