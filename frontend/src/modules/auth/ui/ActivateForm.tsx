import { Link } from 'react-router-dom';
import { useActivate } from '../hooks/useActivate';
import { AuthScreen } from './AuthScreen';

export function ActivateForm() {
  const { code, setCode, isActivating, isActive, error, linkUnavailable, submit } = useActivate();

  if (isActive) {
    return (
      <AuthScreen title="Your account is active" description="You can now sign in to RoomScanner.">
        <section className="rs-auth__message rs-auth__message--success" role="status">
          <h2>Email verified</h2>
          <p>Use the email or phone number and password you registered with.</p>
          <Link className="rs-auth__primary" to="/login">Sign in</Link>
        </section>
      </AuthScreen>
    );
  }

  return (
    <AuthScreen
      title={linkUnavailable ? 'This activation link is unavailable' : 'Activate your account'}
      description={linkUnavailable ? 'It may have expired or already been used.' : 'Use the code from your activation email.'}
    >
      {linkUnavailable && (
        <section className="rs-auth__message rs-auth__message--error" role="alert">
          <h2>Check activation status</h2>
          <p>{error} Try signing in if your account is already active.</p>
          <Link className="rs-auth__secondary" to="/login">Try signing in</Link>
        </section>
      )}
      <form className="auth-form" onSubmit={(event) => { event.preventDefault(); void submit(); }} noValidate>
        <div className="rs-auth__fields">
          <div>
            <label htmlFor="activationCode">Activation code</label>
            <input
              id="activationCode"
              type="password"
              autoComplete="one-time-code"
              required
              disabled={isActivating}
              value={code}
              onChange={(event) => setCode(event.currentTarget.value)}
              aria-invalid={Boolean(error)}
              aria-describedby={error && !linkUnavailable ? 'activation-error' : undefined}
            />
            {error && !linkUnavailable && (
              <p className="rs-auth__field-error" id="activation-error" role="alert">{error}</p>
            )}
          </div>
        </div>
        <div className="rs-auth__form-actions">
          <button type="submit" disabled={isActivating}>
            {isActivating ? 'Activating…' : 'Activate account'}
          </button>
          {!linkUnavailable && <Link className="rs-auth__secondary" to="/login">Back to sign in</Link>}
        </div>
      </form>
    </AuthScreen>
  );
}
