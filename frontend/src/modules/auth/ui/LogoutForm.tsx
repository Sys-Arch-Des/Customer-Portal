import { Link, Navigate } from 'react-router-dom';
import { useLogout } from '../hooks/useLogout';
import { AuthScreen } from './AuthScreen';

export function LogoutForm() {
  const { phase, submit, isRestoring } = useLogout();

  if (isRestoring) {
    return (
      <AuthScreen title="Restoring your session" description="Checking whether you’re still signed in.">
        <p className="rs-auth__message" role="status">One moment…</p>
      </AuthScreen>
    );
  }

  if (phase === 'signedOut') return <Navigate to="/login" replace />;

  if (phase === 'unconfirmed') {
    return (
      <AuthScreen title="You’re signed out" description="You can sign in again any time.">
        <section className="rs-auth__message" role="status">
          <p>You are signed out on this device. Server sign-out could not be confirmed.</p>
          <Link className="rs-auth__secondary" to="/login">Sign in again</Link>
        </section>
      </AuthScreen>
    );
  }

  return (
    <AuthScreen title="Sign out of RoomScanner?" description="You can sign in again to access your bookings.">
      <section className="rs-auth__message">
        <h2>End this session</h2>
        <p>Any unsaved changes in your current form may be lost.</p>
        <form className="auth-form" onSubmit={(event) => { event.preventDefault(); void submit(); }}>
          <div className="rs-auth__form-actions">
            <button type="submit" disabled={phase === 'signingOut'}>
              {phase === 'signingOut' ? 'Signing out…' : 'Sign out'}
            </button>
            <Link className="rs-auth__secondary" to="/">Stay signed in</Link>
          </div>
        </form>
      </section>
    </AuthScreen>
  );
}
