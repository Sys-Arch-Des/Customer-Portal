import { useLayoutEffect, useState, type ReactNode } from 'react';
import { Link, useLocation } from 'react-router-dom';
import { useSession } from '../../../state/session/useSession';
import { usePremiumBadge } from '../../membership/hooks/usePremiumBadge';
import { Converted, formatMoney } from '../../payments/ui/Converted';
import { NotificationBell } from '../../notifications/ui/NotificationBell';
import type { Money } from '../services/catalogueService';
import type { Criteria } from '../criteria';
import '../../../shared/styles/auth-fonts.css';
import './catalogue.css';

export function CatalogueLayout({ children, active }: { children: ReactNode; active?: 'membership' }) {
  const { isAuthenticated } = useSession();
  const { pathname } = useLocation();
  const admin = pathname.startsWith('/admin/');
  const premium = usePremiumBadge(!admin); // an admin has no membership to read
  const section = active ?? (pathname.startsWith('/notifications') ? 'notifications'
    : pathname.startsWith('/membership') ? 'membership'
    : pathname.startsWith('/events') || admin ? 'events'
    : pathname.startsWith('/reviews/') ? 'reviews'
      : /^\/(bookings|booking-quotes|payments)(\/|$)/.test(pathname) ? 'bookings' : 'search');
  const current = (name: string) => (section === name ? 'location' : undefined);
  useLayoutEffect(() => {
    window.scrollTo(0, 0);
  }, [pathname]);
  return (
    <div className="catalogue">
      <header className="stay-header">
        <div>
          <Link className="stay-brand" to="/">RoomScanner</Link>
          <nav aria-label="Main">
            {admin ? <Link to="/admin/events" aria-current={current('events')}>Regional events</Link> : <>
              <Link to="/search" aria-current={current('search')}>Find a stay</Link>
              <Link to="/bookings" aria-current={current('bookings')}>My bookings</Link>
              <Link to="/reviews/me" aria-current={current('reviews')}>My reviews</Link>
              <Link to="/membership" aria-current={current('membership')}>Membership</Link>
              <Link to="/events" aria-current={current('events')}>Events</Link>
            </>}
          </nav>
          {!admin && <NotificationBell />}
          <Link className="stay-account" to={isAuthenticated ? '/logout' : '/login'}>
            {isAuthenticated ? 'Sign out' : 'Sign in'}
            {premium && <span className="stay-premium">Premium</span>}
          </Link>
        </div>
      </header>
      <main>{children}</main>
      <footer>Room Scanner · Customer Portal</footer>
    </div>
  );
}

export function Photo({ url, alt }: { url?: string | null; alt: string }) {
  const [broken, setBroken] = useState(false);
  return (
    <div className="stay-photo">
      {url && !broken
        ? <img src={url} loading="lazy" referrerPolicy="no-referrer" alt={alt} onError={() => setBroken(true)} />
        : <span>Photo unavailable</span>}
    </div>
  );
}

export function Problem({ error, retry }: { error: string; retry: () => void }) {
  return <div className="stay-problem" role="alert">{error} <button onClick={retry}>Try again</button></div>;
}

export function describe(values: string[] | undefined, labels: Record<string, string>) {
  return values?.map(key => Object.hasOwn(labels, key) ? labels[key] : key.replaceAll('_', ' ')).join(' · ');
}

export function dates(criteria: Criteria) {
  return new Intl.DateTimeFormat('en-GB', { dateStyle: 'medium', timeZone: 'UTC' })
    .formatRange(new Date(criteria.checkIn), new Date(criteria.checkOut));
}

export function guests({ adults, children, rooms }: Criteria) {
  return [
    adults + (adults === 1 ? ' adult' : ' adults'),
    children ? children + (children === 1 ? ' child' : ' children') : '',
    rooms + (rooms === 1 ? ' room' : ' rooms'),
  ].filter(Boolean).join(' · ');
}

export function Price({ rate, criteria, mode }: {
  rate: Money | null;
  criteria: Criteria;
  mode: 'provider' | 'room' | 'detail';
}) {
  if (!rate || !/^[A-Z]{3}$/.test(rate.currency) || !Number.isFinite(rate.amount)) return <span>Price unavailable</span>;
  const { checkIn, checkOut, rooms } = criteria;
  const nights = (Date.parse(checkOut) - Date.parse(checkIn)) / 86400000;
  const nightly = formatMoney(rate) + ' / night';
  const total = formatMoney({ amount: rate.amount * nights * rooms, currency: rate.currency });
  const duration = nights + (nights === 1 ? ' night' : ' nights') + ' · ' + rooms + (rooms === 1 ? ' room' : ' rooms');
  const shown = mode === 'detail' ? { amount: rate.amount * nights * rooms, currency: rate.currency } : rate;
  return (
    <div className="stay-price">
      <strong>{mode === 'provider' && 'From '}{mode === 'detail' ? total : nightly}</strong>
      <Converted value={shown} suffix={mode === 'detail' ? '' : ' / night'} />
      <small>{mode === 'detail' ? nightly : total + ' total'} · {duration}</small>
    </div>
  );
}
