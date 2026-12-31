import { useEffect, useState, type FormEvent } from 'react';
import { Link, Navigate } from 'react-router-dom';
import { useSession } from '../../../state/session/useSession';
import { useLogin } from '../hooks/useLogin';
import { AuthPasswordInput } from './AuthPasswordInput';
import { AuthScreen } from './AuthScreen';
import { GoogleSignInButton } from './GoogleSignInButton';

const fields = [
  { name: 'identifier', label: 'Email or phone', type: 'text', autoComplete: 'username' },
  { name: 'password', label: 'Password', type: 'password', autoComplete: 'current-password' },
] as const;

/** Fixed policy text (CP-LOGIN-M02). No per-account remaining-attempt count, so it reveals nothing about the account. */
export const LOCKOUT_POLICY = '5 failed attempts within 1 minute lock sign-in for 15 minutes.';

/** Re-renders once a second until `until` passes; returns the milliseconds left (0 when ended). */
function useTimeLeft(until: number | null) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (until === null) return undefined;
    setNow(Date.now());
    const timer = setInterval(() => {
      const current = Date.now();
      setNow(current);
      if (current >= until) clearInterval(timer);
    }, 1000);
    return () => clearInterval(timer);
  }, [until]);
  // `now` can lag until the effect runs, so never count from an older time than the current one.
  return until === null ? 0 : Math.max(0, until - Math.max(now, Date.now()));
}

function formatTimeLeft(ms: number) {
  const seconds = Math.ceil(ms / 1000);
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`;
}

/** `booking` renders the "Sign in to book" variant for a route that needs a session (Figma signin-for-booking). */
export function LoginForm({ booking }: { booking?: { backTo: string } } = {}) {
  const { submit, isSubmitting, fieldErrors, error, errorCode, lockedUntil, unlockAt: unlockInstant, clearError } = useLogin();
  const { isAuthenticated, user, sessionExpired, restoreStatus, retryRestore } = useSession();
  const [showForm, setShowForm] = useState(false);
  const temporarilyLocked = errorCode === 'ACCOUNT_LOCKED';
  const unavailable = errorCode === 'SIGN_IN_UNAVAILABLE';
  const lockTimeLeft = useTimeLeft(temporarilyLocked ? lockedUntil : null);
  // Without a known end time the lock is shown without a countdown and the form can be reopened.
  const stillLocked = temporarilyLocked && lockedUntil !== null && lockTimeLeft > 0;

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

  if (isAuthenticated) return <Navigate to={user?.role === 'ADMIN' ? '/admin/events' : '/'} replace />;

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
            <Link className="rs-auth__secondary" to="/search">Find a stay</Link>
          </div>
        </section>
      </AuthScreen>
    );
  }

  if (temporarilyLocked) {
    const unlockAt = unlockInstant === null ? null
      : new Date(unlockInstant).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
    return (
      <AuthScreen
        title={stillLocked || lockedUntil === null ? 'Sign-in is locked' : 'Sign-in is available again'}
        description={LOCKOUT_POLICY}
        accountAction="register"
        onSignIn={stillLocked ? undefined : openSignInForm}
      >
        <section className="rs-auth__message rs-auth__message--warning" role="alert">
          <h2>{stillLocked || lockedUntil === null ? 'Too many attempts' : 'You can sign in again'}</h2>
          {stillLocked ? (
            <p>
              Try again at {unlockAt}.{' '}
              <span className="rs-auth__countdown" aria-hidden="true">{formatTimeLeft(lockTimeLeft)} left</span>
            </p>
          ) : (
            <p>{lockedUntil === null ? 'Try signing in again when the lock ends.' : 'The lock has ended.'}</p>
          )}
          <button className="rs-auth__secondary" type="button" onClick={openSignInForm} disabled={stillLocked}>
            Back to sign in
          </button>
        </section>
      </AuthScreen>
    );
  }

  if (unavailable) {
    return (
      <AuthScreen title="Sign-in is temporarily unavailable" description="Your account details are unchanged." onSignIn={openSignInForm}>
        <section className="rs-auth__message rs-auth__message--warning" role="alert">
          <h2>Please try again shortly</h2>
          <p>Wait a moment before attempting to sign in again.</p>
          <button className="rs-auth__secondary" type="button" onClick={openSignInForm}>Back to sign in</button>
        </section>
      </AuthScreen>
    );
  }

  return (
    <AuthScreen
      title={booking ? 'Sign in to book' : 'Welcome back'}
      description={booking ? 'After signing in, you’ll return to the room you selected.'
        : 'Sign in with your email address or phone number.'}
      accountAction="register"
      onSignIn={error ? openSignInForm : undefined}
    >
      <form className="auth-form" onSubmit={handleSubmit} noValidate>
        {error && (
          <div className="rs-auth__message rs-auth__message--error" role="alert">
            <h2>Sign-in failed</h2>
            <p>{errorCode === 'INVALID_CREDENTIALS' ? 'Check your email or phone number and password, then try again.' : error}</p>
            {errorCode === 'INVALID_CREDENTIALS' && <p className="rs-auth__hint">{LOCKOUT_POLICY}</p>}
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
            {isSubmitting ? 'Signing in…' : error ? 'Try again' : booking ? 'Sign in and continue' : 'Sign in'}
          </button>
          {booking && <Link className="rs-auth__secondary" to={booking.backTo}>Back to room</Link>}
          <Link className="rs-auth__secondary rs-auth__create-account" to="/register">Create account</Link>
        </div>
        <GoogleSignInButton disabled={isSubmitting} />
      </form>
    </AuthScreen>
  );
}
