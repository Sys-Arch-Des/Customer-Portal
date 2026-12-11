import { Link } from 'react-router-dom';
import './home-page.css';

export function HomePage() {
  return (
    <main className="page home-page">
      <div className="home-page__mark" aria-hidden="true">R</div>
      <p className="home-page__eyebrow">ROOMSCANNER · CUSTOMER PORTAL</p>
      <h1>Make your next stay feel easy.</h1>
      <p className="home-page__intro">
        Search partner stays, manage bookings and keep the details of every trip together.
      </p>
      <Link className="home-page__link" to="/reviews/me">View my reviews <span aria-hidden="true">→</span></Link>
      <nav className="home-page__auth-links" aria-label="Account">
        <Link to="/register">Create account</Link>
        <Link to="/login">Sign in</Link>
        <Link to="/logout">Sign out</Link>
      </nav>
    </main>
  );
}
