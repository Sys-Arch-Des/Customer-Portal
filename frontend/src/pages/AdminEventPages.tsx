import { useLocation, useNavigate, useParams } from 'react-router-dom';
import { useAdminEvents } from '../modules/events/hooks/useEventAdmin';
import { AdminEventList, AdminRestricted, EventForm } from '../modules/events/ui/AdminEventViews';
import { CatalogueLayout, Problem } from '../modules/search/ui/CatalogueLayout';
import { ActionLink, Notice } from '../modules/bookings/ui/BookingParts';

// `/admin/events`: every event, also past ones (HTTP-12).
export function AdminEventsPage() {
  const { events, problem, retry, remove, deleting, deleteError } = useAdminEvents(useLocation().key);
  return (
    <CatalogueLayout>
      {problem === 'forbidden' ? <AdminRestricted />
        : problem ? <Problem error="Could not load events." retry={retry} />
          : !events ? <p role="status">Loading events…</p>
            : <AdminEventList events={events} deleting={deleting} deleteError={deleteError} onDelete={remove} />}
    </CatalogueLayout>
  );
}

// `/admin/events/new` and `/admin/events/:eventId/edit`.
export function EventEditorPage() {
  const { eventId } = useParams();
  const navigate = useNavigate();
  const { events, cities, problem, retry } = useAdminEvents();
  return <CatalogueLayout>{content()}</CatalogueLayout>;

  function content() {
    if (problem === 'forbidden') return <AdminRestricted />;
    if (problem) return <Problem error="Could not load the event form." retry={retry} />;
    if (!events || !cities) return <p role="status">Loading the event form…</p>;
    const event = events.find(candidate => candidate.eventId === eventId) ?? null;
    if (eventId && !event) {
      return (
        <Notice title="We couldn’t find this event" role="alert"
          actions={<ActionLink to="/admin/events" primary>Back to events</ActionLink>}>
          Another admin may have deleted it.
        </Notice>
      );
    }
    return <EventForm key={eventId ?? 'new'} event={event} cities={cities} onSaved={showList} />;
  }

  // An admin who left the form stays where they are. If that is the list, it loads again.
  function showList(open: boolean) {
    if (open || window.location.pathname === '/admin/events') void navigate('/admin/events', { replace: !open });
  }
}
