import { useState, type FormEvent, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { Action, ActionLink, Details, Notice } from '../../bookings/ui/BookingParts';
import { filterEvents, filterOptions, NO_FILTERS, type EventFilters } from '../hooks/eventFilters';
import { day, period, place, region } from '../hooks/eventFormat';
import type { Favourite } from '../hooks/useEvents';
import type { RegionalEvent } from '../services/eventService';
import { SelectField } from './EventFields';
import './events.css';

export function Intro({ title, children }: { title: string; children: ReactNode }) {
  return <header className="stay-intro bk-intro"><h1>{title}</h1><p>{children}</p></header>;
}

// "Explore regional events with Premium": all that a Standard or expired customer sees.
export function EventsGate() {
  return (
    <>
      <Intro title="Explore regional events with Premium">Find events to plan a stay around.</Intro>
      <Notice title="Premium access required" tone="warning"
        actions={<ActionLink to="/membership" primary>View Premium</ActionLink>}>
        Active Premium members can view event details and save favourites.
      </Notice>
    </>
  );
}

export function EventMissing() {
  return (
    <Notice title="We couldn’t find this event" role="alert"
      actions={<ActionLink to="/events" primary>Back to events</ActionLink>}>
      It may have been removed.
    </Notice>
  );
}

function Tabs({ current }: { current: 'events' | 'favourites' }) {
  return (
    <nav className="ev-tabs" aria-label="Regional events">
      <Link to="/events" aria-current={current === 'events' ? 'page' : undefined}>Explore events</Link>
      <Link to="/events/favourites" aria-current={current === 'favourites' ? 'page' : undefined}>Favourites</Link>
    </nav>
  );
}

export function EventRow({ event, status, children }: {
  event: Pick<RegionalEvent, 'name' | 'startDate' | 'endDate' | 'cityName' | 'province' | 'country'>;
  status?: string;
  children: ReactNode;
}) {
  return (
    <li>
      <h3>{event.name}</h3>
      <p>{period(event)} · {place(event)}</p>
      {status && <span className="ev-status">{status}</span>}
      <div className="bk-actions">{children}</div>
    </li>
  );
}

// "Regional events": the list with filters by country, city and month.
export function EventList({ events }: { events: RegionalEvent[] }) {
  const [filters, setFilters] = useState(NO_FILTERS);
  const found = filterEvents(events, filters);
  if (found.length === 0) {
    const filtered = events.length > 0;
    return (
      <>
        <Intro title="Regional events">
          {filtered ? 'No events match this location or date range.' : 'There are no upcoming events right now.'}
        </Intro>
        <Tabs current="events" />
        {filtered
          ? <Notice title="No matching events" role="status"
              actions={<Action onPress={() => setFilters(NO_FILTERS)}>Change filters</Action>}>
              Try a different country, city or month.
            </Notice>
          : <Notice title="No upcoming events">New events appear here when they are published.</Notice>}
      </>
    );
  }
  return (
    <>
      <Intro title="Regional events">Explore upcoming events in Vietnam and the United States.</Intro>
      <div className="bk-columns">
        <section>
          <Tabs current="events" />
          <h2 className="ev-heading">Upcoming events</h2>
          <ul className="ev-list">
            {found.map(event => (
              <EventRow key={event.eventId} event={event} status={event.isFavourite ? 'Favourited' : undefined}>
                <ActionLink to={'/events/' + event.eventId}>View event</ActionLink>
              </EventRow>
            ))}
          </ul>
        </section>
        <FilterForm events={events} applied={filters} onApply={setFilters} />
      </div>
    </>
  );
}

function FilterForm({ events, applied, onApply }: {
  events: RegionalEvent[];
  applied: EventFilters;
  onApply: (filters: EventFilters) => void;
}) {
  const [draft, setDraft] = useState(applied);
  const { countries, cities, months } = filterOptions(events, draft.country);

  function submit(event: FormEvent) {
    event.preventDefault();
    onApply(draft);
  }

  return (
    <form className="bk-form" onSubmit={submit} aria-label="Filter events">
      <h2>Filter events</h2>
      <SelectField id="event-country" label="Country" empty="All countries" options={countries} value={draft.country}
        onChange={country => setDraft({ ...draft, country, city: '' })} />
      <SelectField id="event-city" label="City" empty="Any city" options={cities} value={draft.city}
        onChange={city => setDraft({ ...draft, city })} />
      <SelectField id="event-month" label="Month" empty="Any month" options={months} value={draft.month}
        onChange={month => setDraft({ ...draft, month })} />
      <Action type="submit">Apply filters</Action>
    </form>
  );
}

// The event itself, and the card that saves or removes it.
export function EventDetail({ event, favourite }: { event: RegionalEvent; favourite: Favourite }) {
  const busy = favourite.pending !== '';
  return (
    <>
      <Intro title={event.name}>{period(event)} · {place(event)}</Intro>
      <div className="bk-columns">
        <section>
          <h2 className="ev-heading ev-heading--first">About this event</h2>
          <p className="ev-description">{event.description}</p>
          <Details title="Event information" rows={[
            ['Starts', day(event.startDate)],
            ['Ends', day(event.endDate)],
            ['Location', event.venue],
            ['Region', region(event)],
          ]} />
        </section>
        <aside className="ev-aside">
          {favourite.error && <p className="bk-problem" role="alert">{favourite.error}</p>}
          {event.isFavourite ? (
            <>
              <Notice title="Saved to favourites" tone="success" role="status" actions={<>
                <ActionLink to="/events/favourites" primary>View favourites</ActionLink>
                <Action loading={busy} onPress={() => void favourite.remove(event.eventId)}>Remove favourite</Action>
              </>}>
                When eligible, you can receive stay suggestions about two months before the event.
              </Notice>
              <ActionLink to={staysNear(event)}>Find nearby stays</ActionLink>
            </>
          ) : (
            <Notice title="Save this event" actions={<>
              <Action primary loading={busy} onPress={() => void favourite.save(event.eventId)}>Save favourite</Action>
              <ActionLink to="/events">Back to events</ActionLink>
            </>}>
              Keep it in your favourites and see eligible stay suggestions.
            </Notice>
          )}
        </aside>
      </div>
    </>
  );
}

function staysNear({ country, city }: RegionalEvent) {
  return '/search?' + new URLSearchParams({ country, city });
}

// "Your favourite events". The stay suggestions of the design come with M2-44.
export function FavouriteList({ events, favourite }: { events: RegionalEvent[]; favourite: Favourite }) {
  const saved = events.filter(event => event.isFavourite);
  return (
    <>
      <Intro title="Your favourite events">
        {saved.length > 0 ? 'Find your saved events in one place.' : 'Saved events will appear here.'}
      </Intro>
      <Tabs current="favourites" />
      {favourite.error && <p className="bk-problem" role="alert">{favourite.error}</p>}
      {saved.length === 0 ? (
        <Notice title="No saved events" actions={<ActionLink to="/events" primary>Explore events</ActionLink>}>
          Explore regional events and save the ones you want to revisit.
        </Notice>
      ) : (
        <>
          <h2 className="ev-heading">Saved events</h2>
          <ul className="ev-list">
            {saved.map(event => (
              <EventRow key={event.eventId} event={event} status="Saved">
                <ActionLink to={'/events/' + event.eventId}>View event</ActionLink>
                <Action loading={favourite.pending === event.eventId}
                  onPress={() => void favourite.remove(event.eventId)}>Remove favourite</Action>
              </EventRow>
            ))}
          </ul>
        </>
      )}
    </>
  );
}
