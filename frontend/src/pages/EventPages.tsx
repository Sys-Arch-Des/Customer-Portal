import type { ReactNode } from 'react';
import { useParams } from 'react-router-dom';
import { useEvent, useEvents, type EventProblem } from '../modules/events/hooks/useEvents';
import { EventDetail, EventList, EventMissing, EventsGate, FavouriteList } from '../modules/events/ui/EventViews';
import { CatalogueLayout, Problem } from '../modules/search/ui/CatalogueLayout';

// `/events`: ongoing and upcoming events for Premium customers (HTTP-11).
export function EventsPage() {
  const { events, problem, retry } = useEvents();
  return <EventFrame problem={problem} retry={retry}>{events && <EventList events={events} />}</EventFrame>;
}

// `/events/favourites`: the customer's saved events.
export function FavouriteEventsPage() {
  const { events, problem, retry, favourite } = useEvents();
  return (
    <EventFrame problem={problem} retry={retry}>
      {events && <FavouriteList events={events} favourite={favourite} />}
    </EventFrame>
  );
}

// `/events/:eventId`: one event, to save or remove (HTTP-13).
export function EventDetailPage() {
  const { eventId = '' } = useParams();
  return <EventDetailView key={eventId} eventId={eventId} />;
}

function EventDetailView({ eventId }: { eventId: string }) {
  const { event, problem, retry, favourite } = useEvent(eventId);
  return (
    <EventFrame problem={problem} retry={retry}>
      {event && <EventDetail event={event} favourite={favourite} />}
    </EventFrame>
  );
}

function EventFrame({ problem, retry, children }: {
  problem: EventProblem | null;
  retry: () => void;
  children: ReactNode;
}) {
  return (
    <CatalogueLayout>
      {problem === 'locked' ? <EventsGate />
        : problem === 'missing' ? <EventMissing />
          : problem ? <Problem error="Could not load events." retry={retry} />
            : children || <p role="status">Loading events…</p>}
    </CatalogueLayout>
  );
}
