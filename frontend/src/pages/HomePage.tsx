import { Link } from 'react-router-dom';
import { useSession } from '../state/session/useSession';
import './home-page.css';

export function HomePage() {
  const { isAuthenticated, restoreStatus } = useSession();

  return (
    <main className="page home-page">
      <div className="home-page__mark" aria-hidden="true">R</div>
      <p className="home-page__eyebrow">ROOMSCANNER · CUSTOMER PORTAL</p>
      <h1>Make your next stay feel easy.</h1>
      <p className="home-page__intro">
        Search partner stays, manage bookings and keep the details of every trip together.
      </p>
      <nav className="home-page__actions" aria-label="Main">
        <Link className="home-page__link" to="/search">Find a stay <span aria-hidden="true">→</span></Link>
        <Link to="/bookings">My bookings</Link>
        <Link to="/reviews/me">View my reviews</Link>
      </nav>
      <nav aria-label="Account">
        {restoreStatus === 'restoring' ? (
          <span role="status">Restoring your session…</span>
        ) : isAuthenticated ? (
          <>
            <Link to="/profile">My profile</Link>{' · '}
            <Link to="/logout">Sign out</Link>
          </>
        ) : (
          <>
            <Link to="/login">Sign in</Link>{' · '}
            <Link to="/register">Create an account</Link>
          </>
        )}
      </nav>
    </main>
  );
}
