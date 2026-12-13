import { Link } from 'react-router-dom';
import { getActivationSupportUrl } from '../../../shared/config/activationSupport';
import { useActivate } from '../hooks/useActivate';
import { AuthScreen } from './AuthScreen';

export function ActivateForm() {
  const { code, setCode, isActivating, isActive, error, recovery, submit, useDifferentCode } = useActivate();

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

  if (recovery) {
    const accountConflict = recovery === 'account';
    const activationSupportUrl = getActivationSupportUrl();
    return (
      <AuthScreen
        title={accountConflict ? 'This account can no longer be activated' : 'This activation link is unavailable'}
        description={accountConflict
          ? 'The account is no longer pending activation. A different code won’t change its status.'
          : 'It may have expired or already been used.'}
      >
        <section className="rs-auth__message rs-auth__message--warning" role="alert">
          <h2>Check activation status</h2>
          <p>{error && `${error} `}Try signing in if your account is already active.</p>
          <div className="rs-auth__form-actions">
            <Link className="rs-auth__primary" to="/login">Back to sign in</Link>
            {!accountConflict && (
              <button className="rs-auth__secondary" type="button" onClick={useDifferentCode}>
                Enter a different code
              </button>
            )}
            {activationSupportUrl && <a href={activationSupportUrl}>Contact RoomScanner support</a>}
          </div>
        </section>
      </AuthScreen>
    );
  }

  return (
    <AuthScreen title="Activate your account" description="Use the code from your activation email.">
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
              aria-describedby={error ? 'activation-error' : undefined}
            />
            {error && (
              <p className="rs-auth__field-error" id="activation-error" role="alert">{error}</p>
            )}
          </div>
        </div>
        <div className="rs-auth__form-actions rs-auth__form-actions--stack-mobile">
          <button type="submit" disabled={isActivating}>
            {isActivating ? 'Activating…' : 'Activate account'}
          </button>
          <Link className="rs-auth__secondary" to="/login">Back to sign in</Link>
        </div>
      </form>
    </AuthScreen>
  );
}
