import { useCallback, useEffect, useRef, useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { adminEventService, type AdminEvent, type EventCity, type EventInput } from '../services/eventService';

export type AdminProblem = 'forbidden' | 'failed';

export const EMPTY_EVENT: EventInput = {
  name: '', description: '', city: '', province: '', venue: '', startDate: '', endDate: '',
};

const problemOf = (cause: unknown): AdminProblem =>
  cause instanceof HttpError && cause.status === 403 ? 'forbidden' : 'failed';

// The events and the cities of the form. The server decides who is an admin, so 403 is a normal answer here.
export function useAdminEvents(visit = '') {
  const [data, setData] = useState<{ events: AdminEvent[]; cities: EventCity[] } | null>(null);
  const [problem, setProblem] = useState<AdminProblem | null>(null);
  const [attempt, setAttempt] = useState(0);
  const [deleting, setDeleting] = useState(false);
  const [deleteError, setDeleteError] = useState('');

  useEffect(() => {
    const request = new AbortController();
    Promise.all([adminEventService.list(request.signal), adminEventService.cities(request.signal)])
      .then(([events, cities]) => {
        if (!request.signal.aborted) setData({ events, cities });
      }).catch((cause: unknown) => {
        if (!request.signal.aborted) setProblem(problemOf(cause));
      });
    return () => request.abort();
  }, [attempt, visit]);

  const retry = useCallback(() => {
    setProblem(null);
    setAttempt(count => count + 1);
  }, []);

  // True when the event is gone, also when another admin deleted it first.
  async function remove(eventId: string) {
    setDeleting(true);
    setDeleteError('');
    try {
      await adminEventService.delete(eventId);
    } catch (cause) {
      if (!(cause instanceof HttpError && cause.status === 404)) {
        if (problemOf(cause) === 'forbidden') setProblem('forbidden');
        else setDeleteError('We couldn’t delete this event. Try again.');
        return false;
      }
    } finally {
      setDeleting(false);
    }
    setData(current => current && { ...current, events: current.events.filter(event => event.eventId !== eventId) });
    return true;
  }

  return { events: data?.events, cities: data?.cities, problem, retry, remove, deleting, deleteError };
}

export type EventErrors = Partial<Record<keyof EventInput, string>>;

// The same rules as the server, so most mistakes are shown without a request.
export function validateEvent(input: EventInput): EventErrors {
  const errors: EventErrors = {};
  if (!input.name.trim()) errors.name = 'Enter the event name.';
  if (!input.city) errors.city = 'Choose a city from the list.';
  if (!input.venue.trim()) errors.venue = 'Enter the location or address.';
  if (!input.startDate) errors.startDate = 'Enter the start date.';
  if (!input.endDate) errors.endDate = 'Enter the end date.';
  else if (input.startDate && input.endDate < input.startDate) {
    errors.endDate = 'End date must not be before start date.';
  }
  if (!input.description.trim()) errors.description = 'Enter a description.';
  return errors;
}

function inputOf(event: AdminEvent): EventInput {
  const { name, description, city, province, venue, startDate, endDate } = event;
  return { name, description, city, province: province ?? '', venue, startDate, endDate };
}

// Only the fields this admin edited. The server keeps the others, also when another admin changed them meanwhile.
function changesOf(event: AdminEvent, input: EventInput): Partial<EventInput> {
  const saved = inputOf(event);
  const fields = Object.keys(input) as (keyof EventInput)[];
  return Object.fromEntries(fields.filter(field => input[field] !== saved[field]).map(field => [field, input[field]]));
}

// Create without an event, edit with one (HTTP-12). `onSaved` gets false when the admin left the form meanwhile.
export function useEventForm(event: AdminEvent | null, onSaved: (open: boolean) => void) {
  const [input, setInput] = useState<EventInput>(() => event ? inputOf(event) : EMPTY_EVENT);
  const [errors, setErrors] = useState<EventErrors>({});
  const [invalidSubmit, setInvalidSubmit] = useState(0);
  const [problem, setProblem] = useState('');
  const [saving, setSaving] = useState(false);
  const open = useRef(false);
  useEffect(() => {
    open.current = true;
    return () => { open.current = false; };
  }, []);

  function edit(field: keyof EventInput, value: string) {
    setInput(current => ({ ...current, [field]: value }));
    setErrors(({ [field]: _, ...others }) => others);
  }

  async function save() {
    if (saving) return;
    const found = validateEvent(input);
    setErrors(found);
    setProblem('');
    if (Object.keys(found).length > 0) {
      setInvalidSubmit(count => count + 1);
      return;
    }
    setSaving(true);
    try {
      if (event) {
        const changes = changesOf(event, input);
        if (Object.keys(changes).length > 0) await adminEventService.update(event.eventId, changes);
      } else {
        await adminEventService.create(input);
      }
      onSaved(open.current);
    } catch (cause) {
      const fields = cause instanceof HttpError ? cause.error.fieldErrors ?? [] : [];
      if (fields.length > 0) {
        setErrors(Object.fromEntries(fields.map(({ field, message }) => [field, message])));
        setInvalidSubmit(count => count + 1);
      } else if (cause instanceof HttpError && [403, 404].includes(cause.status)) setProblem(cause.error.message);
      else setProblem('We couldn’t save the event. Try again.');
    } finally {
      setSaving(false);
    }
  }

  return { input, errors, invalidSubmit, problem, saving, edit, save };
}
