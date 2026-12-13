import { useState, type FormEvent } from 'react';
import { Link, Navigate } from 'react-router-dom';
import { useSession } from '../../../state/session/useSession';
import { useLogin } from '../hooks/useLogin';
import { AuthPasswordInput } from './AuthPasswordInput';
import { AuthScreen } from './AuthScreen';

const fields = [
  { name: 'identifier', label: 'Email or phone', type: 'text', autoComplete: 'username' },
  { name: 'password', label: 'Password', type: 'password', autoComplete: 'current-password' },
] as const;

export function LoginForm() {
  const { submit, isSubmitting, fieldErrors, error, errorCode, clearError } = useLogin();
  const { isAuthenticated, sessionExpired, restoreStatus, retryRestore } = useSession();
  const [showForm, setShowForm] = useState(false);
  const temporarilyLocked = errorCode === 'ACCOUNT_LOCKED';
  const unavailable = errorCode === 'SIGN_IN_UNAVAILABLE';

  function openSignInForm() {
    setShowForm(true);
    clearError();
  }

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    void submit({
      identifier: String(form.get('identifier') ?? '').trim(),
      password: String(form.get('password') ?? ''),
    });
  }

  if (isAuthenticated) return <Navigate to="/" replace />;

  if (restoreStatus === 'restoring') {
    return (
      <AuthScreen title="Restoring your session" description="Checking whether you’re still signed in." accountAction="register">
        <p className="rs-auth__message" role="status">One moment…</p>
      </AuthScreen>
    );
  }

  if (restoreStatus === 'failed' && !showForm) {
    return (
      <AuthScreen title="We couldn’t restore your session" description="Try reconnecting or sign in again." accountAction="register">
        <section className="rs-auth__message rs-auth__message--warning" role="alert">
          <h2>Connection unavailable</h2>
          <p>Check your connection and try again.</p>
          <div className="rs-auth__form-actions">
            <button className="rs-auth__primary" type="button" onClick={retryRestore}>Try again</button>
            <button className="rs-auth__secondary" type="button" onClick={() => setShowForm(true)}>Sign in</button>
          </div>
        </section>
      </AuthScreen>
    );
  }

  if (sessionExpired && !showForm) {
    return (
      <AuthScreen title="Sign in to continue" description="Your session has ended." onSignIn={openSignInForm}>
        <section className="rs-auth__message rs-auth__message--warning" role="status">
          <h2>Your session has expired</h2>
          <p>Sign in to access your account or return to public room search.</p>
          <div className="rs-auth__form-actions">
            <button className="rs-auth__primary" type="button" onClick={openSignInForm}>Sign in</button>
            <Link className="rs-auth__secondary" to="/">Find a stay</Link>
          </div>
        </section>
      </AuthScreen>
    );
  }

  if (temporarilyLocked || unavailable) {
    return (
      <AuthScreen
        title={temporarilyLocked ? 'Try signing in again later' : 'Sign-in is temporarily unavailable'}
        description={temporarilyLocked
          ? 'Your account is temporarily locked after several unsuccessful attempts.'
          : 'Your account details are unchanged.'}
        onSignIn={openSignInForm}
      >
        <section className="rs-auth__message rs-auth__message--warning" role="alert">
          <h2>{temporarilyLocked ? 'Too many attempts' : 'Please try again shortly'}</h2>
          <p>{temporarilyLocked
            ? 'Try signing in again when the lockout ends.'
            : 'Wait a moment before attempting to sign in again.'}</p>
          <button className="rs-auth__secondary" type="button" onClick={openSignInForm}>Back to sign in</button>
        </section>
      </AuthScreen>
    );
  }

  return (
    <AuthScreen
      title="Welcome back"
      description="Sign in with your email address or phone number."
      accountAction="register"
      onSignIn={error ? openSignInForm : undefined}
    >
      <form className="auth-form" onSubmit={handleSubmit} noValidate>
        {error && (
          <div className="rs-auth__message rs-auth__message--error" role="alert">
            <h2>Sign-in failed</h2>
            <p>{errorCode === 'INVALID_CREDENTIALS' ? 'Check your email or phone number and password, then try again.' : error}</p>
            {errorCode === 'ACCOUNT_NOT_ACTIVATED' && <Link to="/activate">Activate your account</Link>}
          </div>
        )}
        <h2>Sign in</h2>
        <div className="rs-auth__fields">
          {fields.map(({ name, label, type, autoComplete }) => {
            const fieldError = fieldErrors[name];
            const errorId = name + '-error';
            const props = {
              id: name, name, autoComplete, disabled: isSubmitting, required: true,
              'aria-invalid': Boolean(fieldError),
              'aria-describedby': fieldError ? errorId : undefined,
            };
            return (
              <div key={name}>
                <label htmlFor={name}>{label}</label>
                {type === 'password' ? <AuthPasswordInput {...props} /> : <input {...props} type={type} />}
                {fieldError && <p className="rs-auth__field-error" id={errorId}>{fieldError}</p>}
              </div>
            );
          })}
        </div>
        <div className="rs-auth__form-actions rs-auth__form-actions--stack-mobile">
          <button type="submit" disabled={isSubmitting}>
            {isSubmitting ? 'Signing in…' : error ? 'Try again' : 'Sign in'}
          </button>
          <Link className="rs-auth__secondary rs-auth__create-account" to="/register">Create account</Link>
        </div>
      </form>
    </AuthScreen>
  );
}
