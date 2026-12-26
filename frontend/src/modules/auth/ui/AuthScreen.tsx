import type { ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { useSession } from '../../../state/session/useSession';
import '../../../shared/styles/auth-fonts.css';
import './auth-screen.css';

interface AuthScreenProps {
  title: string;
  description: string;
  children: ReactNode;
  accountAction?: 'login' | 'register';
  onSignIn?: () => void;
}

export function AuthScreen({ title, description, children, accountAction = 'login', onSignIn }: AuthScreenProps) {
  const { isAuthenticated } = useSession();

  return (
    <div className="rs-auth">
      <header className="rs-auth__header">
        <div className="rs-auth__bar rs-auth__container">
          <Link className="rs-auth__brand" to="/">RoomScanner</Link>
          {isAuthenticated && (
            <nav className="rs-auth__nav" aria-label="Main">
              <Link to="/search">Find a stay</Link>
              <Link to="/bookings">My bookings</Link>
              <Link to="/reviews/me">My reviews</Link>
            </nav>
          )}
          <nav className="rs-auth__actions" aria-label="Account">
            {isAuthenticated ? (
              <Link className="rs-auth__secondary" to="/logout">Sign out</Link>
            ) : onSignIn ? (
              <button className="rs-auth__secondary" type="button" onClick={onSignIn}>Sign in</button>
            ) : (
              <Link className="rs-auth__secondary" to={accountAction === 'login' ? '/login' : '/register'}>
                {accountAction === 'login' ? 'Sign in' : 'Create account'}
              </Link>
            )}
          </nav>
        </div>
      </header>

      <main className="rs-auth__main rs-auth__container">
        <div className="rs-auth__heading">
          <h1>{title}</h1>
          <p>{description}</p>
        </div>
        {children}
      </main>

      <footer className="rs-auth__container rs-auth__footer">Room Scanner - Customer Portal</footer>
    </div>
  );
}
