import { useRef, type FormEvent } from 'react';
import type { Money, Quote } from '../services/bookingService';
import { ROOM_MESSAGE, useStayDetails, type StaySelection } from '../hooks/useStayDetails';
import { Action, ActionLink, CountField, Details, Notice } from './BookingParts';
import { dateRange, money, nights, party, stayDates } from './format';
import { Converted } from '../../payments/ui/Converted';

export interface BookableRoom {
  roomId: string;
  platformId?: string;
  name: string;
  providerName: string;
  pricePerNight: Money | null;
}

interface StayDetailsProps {
  room: BookableRoom;
  stay: { checkIn: string; checkOut: string };
  initial: StaySelection;
  roomPath: string;
  providerPath: string | null;
  searchPath: string;
  onQuoted: (quote: Quote) => void;
}

/** "Select rooms and guests" (stay-details), its guest-count error and the unavailable room (Figma M2-09). */
export function StayDetails({ room, stay, initial, roomPath, providerPath, searchPath, onQuoted }: StayDetailsProps) {
  const { selection, change, submit, submitting, problem } = useStayDetails(
    { roomId: room.roomId, platformId: room.platformId, ...stay }, initial, onQuoted);
  const roomsField = useRef<HTMLSelectElement | null>(null);
  const guestError = problem?.kind === 'guests';

  if (problem?.kind === 'unavailable') {
    return (
      <>
        <header className="stay-intro bk-intro">
          <h1>This room is unavailable</h1>
          <p>{room.providerName} · {room.name}</p>
        </header>
        <Notice title="No room for these dates" tone="warning" role="alert" actions={<>
          <ActionLink to={providerPath ?? searchPath} primary>See other rooms</ActionLink>
          <ActionLink to={searchPath}>Change dates</ActionLink>
        </>}>
          At least one night of this stay is no longer available. Choose another room or change your dates.
        </Notice>
      </>
    );
  }

  function handleSubmit(event: FormEvent) {
    event.preventDefault();
    void submit();
  }

  const estimate = room.pricePerNight && { amount: room.pricePerNight.amount * nights(stay.checkIn, stay.checkOut) * selection.rooms,
    currency: room.pricePerNight.currency };

  return (
    <>
      <header className="stay-intro bk-intro">
        <h1>{guestError ? 'Check your guest count' : 'Select rooms and guests'}</h1>
        <p>{room.providerName} · {room.name}{guestError ? '' : ' · ' + dateRange(stay.checkIn, stay.checkOut)}</p>
      </header>
      <div className={guestError ? 'bk-single' : 'bk-columns'}>
        <form className="bk-form" onSubmit={handleSubmit} noValidate>
          <h2>Who is staying?</h2>
          {!guestError && <p className="bk-help">
            Select at least one guest per room. The quote shows the final room price and any eligible member discount.
          </p>}
          {problem?.kind === 'message' && <div className="bk-problem" role="alert">{problem.message}</div>}
          <CountField id="stay-rooms" label="Rooms" value={selection.rooms} min={1} max={10}
            error={guestError ? ROOM_MESSAGE : null} onChange={value => change('rooms', value)}
            fieldRef={node => { roomsField.current = node; }} />
          <CountField id="stay-adults" label="Adults" value={selection.adults} min={1} max={20}
            onChange={value => change('adults', value)} />
          <CountField id="stay-children" label="Children" value={selection.children} min={0} max={10}
            onChange={value => change('children', value)} />
          <div className="bk-actions bk-actions--form">
            {guestError
              ? <Action primary onPress={() => roomsField.current?.focus()}>Change room count</Action>
              : <>
                <Action primary type="submit" loading={submitting}>
                  {submitting ? 'Requesting a quote…' : problem?.kind === 'message' && problem.retryable ? 'Try again' : 'Request a quote'}
                </Action>
                <ActionLink to={roomPath}>Back to room</ActionLink>
              </>}
          </div>
        </form>
        {!guestError && (
          <aside>
            <Details title="Your stay" rows={[
              ['Property', room.providerName],
              ['Room', room.name + ' · ' + party(selection.adults, selection.children)],
              ['Dates', stayDates(stay.checkIn, stay.checkOut)],
              ['Estimated total', estimate ? <>{money(estimate)}<Converted value={estimate} /></> : 'Available with quote'],
            ]} />
          </aside>
        )}
      </div>
    </>
  );
}
