import { useState } from 'react';
import { dateRange, money, statusLabel } from '../../bookings/ui/format';
import type { Notification, SuggestedProvider } from '../services/notificationService';
import './notifications.css';

// The text under the title. An event shows its dates and place in the format of the other pages.
export function notificationText({ event, message }: Notification) {
  return event ? dateRange(event.startDate, event.endDate) + ' · ' + event.venue + ', ' + event.cityName : message;
}

// The highest rated providers in the city of a favourite event, at most two (CP-EVENT-M02).
export function StaySuggestions({ providers }: { providers: SuggestedProvider[] }) {
  if (providers.length === 0) return <p>No stays to suggest right now.</p>;
  return (
    <ul className="nt-stays" aria-label="Suggested stays">
      {providers.map(provider => (
        <li key={provider.providerId}>
          <Logo url={provider.logoUrl} name={provider.name} />
          <div>
            <h4>{provider.name}</h4>
            <p>{[provider.category && statusLabel(provider.category),
              provider.overallRating == null ? 'No reviews yet' : provider.overallRating + ' / 5']
              .filter(Boolean).join(' · ')}</p>
          </div>
          <span className="nt-price">{money(provider.pricePerNight)} <small>per night</small></span>
        </li>
      ))}
    </ul>
  );
}

// The name is next to the logo, so screen readers skip it.
function Logo({ url, name }: { url: string | null; name: string }) {
  const [broken, setBroken] = useState(false);
  if (!url || broken) return <span className="nt-logo" aria-hidden="true">{name.charAt(0).toUpperCase()}</span>;
  return <img className="nt-logo" src={url} alt="" loading="lazy" referrerPolicy="no-referrer"
    onError={() => setBroken(true)} />;
}