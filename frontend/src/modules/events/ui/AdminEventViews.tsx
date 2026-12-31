import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Action, ActionLink, Notice } from '../../bookings/ui/BookingParts';
import { countryName, period } from '../hooks/eventFormat';
import { useEventForm } from '../hooks/useEventAdmin';
import type { AdminEvent, EventCity } from '../services/eventService';
import { EventRow, Intro } from './EventViews';
import { SelectField, TextField } from './EventFields';
import './events.css';

export function AdminRestricted() {
  return (
    <>
      <Intro title="Event management is restricted">
        Only Customer Portal administrators can manage regional events.
      </Intro>
      <Notice title="You don’t have permission" tone="danger" role="alert"
        actions={<ActionLink to="/events" primary>Back to regional events</ActionLink>}>
        Return to the customer events page.
      </Notice>
    </>
  );
}

function statusOf({ endsAt, favouriteCount }: AdminEvent) {
  return (Date.parse(endsAt) < Date.now() ? 'Ended' : 'Published') + ' · '
    + favouriteCount + (favouriteCount === 1 ? ' favourite' : ' favourites');
}

export function AdminEventList({ events, deleting, deleteError, onDelete }: {
  events: AdminEvent[];
  deleting: boolean;
  deleteError: string;
  onDelete: (eventId: string) => Promise<boolean>;
}) {
  const [asked, setAsked] = useState<AdminEvent | null>(null);
  const [deleted, setDeleted] = useState(false);

  async function confirm() {
    if (!asked) return;
    setDeleted(await onDelete(asked.eventId));
    setAsked(null);
  }

  if (deleted) {
    return (
      <>
        <Intro title="Event deleted">The event is no longer shown to customers.</Intro>
        <Notice title="Deletion complete" tone="success" role="status"
          actions={<Action primary onPress={() => setDeleted(false)}>Back to events</Action>}>
          The remaining events are still available in the event list.
        </Notice>
      </>
    );
  }
  return (
    <>
      <Intro title="Manage regional events">Create, update and remove Customer Portal events.</Intro>
      {deleteError && <p className="bk-problem" role="alert">{deleteError}</p>}
      {events.length === 0 ? (
        <Notice title="No events yet" actions={<ActionLink to="/admin/events/new" primary>Create event</ActionLink>}>
          Events are shown to customers with active Premium.
        </Notice>
      ) : (
        <>
          <h2 className="ev-heading ev-heading--first">Published events</h2>
          <ul className="ev-list">
            {events.map(event => (
              <EventRow key={event.eventId} event={event} status={statusOf(event)}>
                <ActionLink to={'/admin/events/' + event.eventId + '/edit'}>Edit event</ActionLink>
                <Action onPress={() => setAsked(event)}>Delete event</Action>
              </EventRow>
            ))}
          </ul>
          <div className="ev-create"><ActionLink to="/admin/events/new" primary>Create event</ActionLink></div>
        </>
      )}
      {asked && <DeleteDialog event={asked} deleting={deleting} onKeep={() => setAsked(null)}
        onDelete={() => void confirm()} />}
    </>
  );
}

function DeleteDialog({ event, deleting, onKeep, onDelete }: {
  event: AdminEvent;
  deleting: boolean;
  onKeep: () => void;
  onDelete: () => void;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    dialog.current?.showModal();
  }, []);
  return (
    <dialog ref={dialog} className="ev-dialog" aria-labelledby="delete-title" aria-describedby="delete-text"
      onCancel={cancel => { cancel.preventDefault(); if (!deleting) onKeep(); }}>
      <h2 id="delete-title">Delete this regional event?</h2>
      <p id="delete-text">
        {event.name} ({period(event)}) will be removed. Customers will no longer see the event or its suggestions.
        {event.favouriteCount > 0 && ' It is saved by ' + (event.favouriteCount === 1 ? '1 customer.'
          : event.favouriteCount + ' customers.')}
      </p>
      <div className="bk-actions">
        {!deleting && <Action onPress={onKeep}>Keep event</Action>}
        <Action primary loading={deleting} onPress={onDelete}>Delete event</Action>
      </div>
    </dialog>
  );
}

// "Create a regional event" and "Edit regional event".
export function EventForm({ event, cities, onSaved }: {
  event: AdminEvent | null;
  cities: EventCity[];
  onSaved: (open: boolean) => void;
}) {
  const { input, errors, problem, saving, edit, save } = useEventForm(event, onSaved);
  const [country, setCountry] = useState(event?.country ?? cities[0]?.country ?? '');
  const form = useRef<HTMLFormElement>(null);
  const focusError = useRef(false);

  // Moves to the first field with an error once after a failed save, not while the admin types.
  useEffect(() => {
    if (saving || !focusError.current) return;
    focusError.current = false;
    form.current?.querySelector<HTMLElement>('[aria-invalid=true]')?.focus();
  }, [errors, saving]);

  function submit(submitted: FormEvent) {
    submitted.preventDefault();
    focusError.current = true;
    void save();
  }

  const countries = [...new Set(cities.map(city => city.country))]
    .map(code => ({ value: code, label: countryName(code) }));
  const options = cities.filter(city => city.country === country)
    .map(({ code, name }) => ({ value: code, label: name }));
  const field = (name: keyof typeof input) => ({
    id: 'event-' + name, value: input[name], error: errors[name], disabled: saving,
    onChange: (value: string) => edit(name, value),
  });

  return (
    <>
      <Intro title={event ? 'Edit regional event' : 'Create a regional event'}>
        {event ? event.name : 'Events are shown to customers with active Premium.'}
      </Intro>
      <form ref={form} className="bk-form ev-form" onSubmit={submit} noValidate>
        <h2>Event details</h2>
        <div className="ev-fields">
          <TextField label="Event name" maxLength={150} {...field('name')} />
          <SelectField id="event-country" label="Country" options={countries} value={country} disabled={saving}
            onChange={code => { setCountry(code); edit('city', ''); }} />
          <TextField label="Province or state (optional)" maxLength={100} {...field('province')} />
          <SelectField label="City" options={options} empty="Choose a city" {...field('city')} />
          <TextField label="Starts on" type="date" {...field('startDate')} />
          <TextField label="Ends on" type="date" min={input.startDate || undefined} {...field('endDate')} />
          <TextField label="Location or address" maxLength={200} {...field('venue')} />
          <TextField label="Description" multiline maxLength={2000} {...field('description')} />
        </div>
        {problem && <p className="bk-problem" role="alert">{problem}</p>}
        <div className="bk-actions bk-actions--form">
          <Action primary type="submit" loading={saving}>
            {saving ? 'Saving…' : event ? 'Save changes' : 'Publish event'}
          </Action>
          {!saving && <ActionLink to="/admin/events">Cancel</ActionLink>}
        </div>
      </form>
    </>
  );
}
