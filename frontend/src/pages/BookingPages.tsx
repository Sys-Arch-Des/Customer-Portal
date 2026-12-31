import { useCallback, useMemo } from 'react';
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom';
import { criteriaQuery, readCriteria, searchError, validStay, type Criteria } from '../modules/search/criteria';
import { useRoomDetail } from '../modules/search/hooks/useCatalogue';
import { CatalogueLayout, Problem } from '../modules/search/ui/CatalogueLayout';
import type { Quote } from '../modules/bookings/services/bookingService';
import { StayDetails } from '../modules/bookings/ui/StayDetails';
import { QuoteHold } from '../modules/bookings/ui/QuoteHold';
import { MyBookings } from '../modules/bookings/ui/MyBookings';
import { BookingStatus } from '../modules/bookings/ui/BookingStatus';
import { Notice, ActionLink } from '../modules/bookings/ui/BookingParts';

export function MyBookingsPage() {
  return <CatalogueLayout><MyBookings /></CatalogueLayout>;
}

export function BookingStatusPage() {
  const { orderId, paymentId } = useParams();
  const target = useMemo(() => paymentId ? { paymentId } : { orderId: orderId! }, [paymentId, orderId]);
  return <CatalogueLayout>
    {paymentId === 'unknown' ? <Notice title="We couldn’t identify your payment" role="alert" tone="warning"
      actions={<ActionLink to="/bookings">My bookings</ActionLink>}>
      Check your bookings before trying another payment.
    </Notice> : <BookingStatus key={paymentId ? 'payment-' + paymentId : orderId} target={target} />}
  </CatalogueLayout>;
}

/** Navigation state carried from the room to the quote, so a reload keeps the held quote on screen. */
export interface QuoteState {
  quote: Quote;
  providerName: string;
  roomName: string;
  query: string;
  providerId: string;
}

function paths(roomId: string, providerId: string | undefined, query: string, criteriaValid: boolean) {
  return {
    roomPath: '/rooms/' + encodeURIComponent(roomId) + '?' + query,
    providerPath: providerId && criteriaValid ? '/providers/' + encodeURIComponent(providerId) + '/rooms?' + query : null,
    searchPath: criteriaValid ? '/search?' + query : '/search',
  };
}

/** `/rooms/:roomId/book`: choose rooms and guests, then request the quote (HTTP-18). Signed-in customers only. */
export function StayDetailsPage() {
  const { roomId = '' } = useParams();
  const { search, state } = useLocation();
  const criteria = useMemo(() => readCriteria(new URLSearchParams(search)), [search]);
  // Partner IDs are scoped to their PP. A bookmarked link must never quote a same-ID local room.
  if (new URLSearchParams(search).has('platformId')) {
    return <CatalogueLayout><p role="alert">Partner bookings are not available yet.{' '}
      <Link to={'/rooms/' + encodeURIComponent(roomId) + search}>Back to room</Link>
    </p></CatalogueLayout>;
  }
  // Check the dates before mounting the room, so a past or over-long stay never calls HTTP-17.
  if (!validStay(criteria)) {
    return <CatalogueLayout><p role="alert">Choose your stay dates first. <Link to="/search">Find a stay</Link></p></CatalogueLayout>;
  }
  return <StayDetailsRoom roomId={roomId} criteria={criteria} knownName={state?.providerName} />;
}

function StayDetailsRoom({ roomId, criteria, knownName }: { roomId: string; criteria: Criteria; knownName?: string }) {
  const navigate = useNavigate();
  const { data: room, error, retry, providerName } = useRoomDetail(roomId, criteria, knownName);
  const query = criteriaQuery(criteria).toString();
  const links = paths(roomId, room?.providerId, query, !searchError(criteria));

  const onQuoted = useCallback((quote: Quote) => {
    const next: QuoteState = { quote, providerName: providerName ?? '', roomName: room?.name ?? '', query,
      providerId: room?.providerId ?? quote.providerId };
    navigate('/booking-quotes/' + encodeURIComponent(quote.quoteId), { state: next });
  }, [navigate, providerName, query, room]);

  return (
    <CatalogueLayout>
      <Link className="stay-back" to={links.roomPath}>← Back to room</Link>
      {!room
        ? error ? <Problem error={error} retry={retry} /> : <p role="status">Loading room…</p>
        : <StayDetails
          room={{ roomId: room.roomId, name: room.name, providerName: providerName ?? '', pricePerNight: room.pricePerNight }}
          stay={{ checkIn: criteria.checkIn, checkOut: criteria.checkOut }}
          initial={{ rooms: criteria.rooms, adults: criteria.adults, children: criteria.children }}
          onQuoted={onQuoted} {...links} />}
    </CatalogueLayout>
  );
}

/** `/booking-quotes/:quoteId`: the held quote and its expiry, then checkout (HTTP-19). */
export function QuoteHoldPage() {
  const { quoteId } = useParams();
  const state = useLocation().state as QuoteState | null;
  if (!state?.quote || state.quote.quoteId !== quoteId) {
    return (
      <CatalogueLayout>
        <Notice title="This quote isn’t open here" tone="neutral" role="status"
          actions={<ActionLink to="/search" primary>Find a stay</ActionLink>}>
          Open the room again to request a new quote.
        </Notice>
      </CatalogueLayout>
    );
  }
  const { quote, providerName, roomName, query, providerId } = state;
  const criteria = { ...readCriteria(new URLSearchParams(query)), adults: quote.adults,
    children: quote.children, rooms: quote.quantity, checkIn: quote.checkIn, checkOut: quote.checkOut };
  const links = paths(quote.roomId, providerId, criteriaQuery(criteria).toString(), !searchError(criteria));
  return (
    <CatalogueLayout>
      <QuoteHold key={quote.quoteId} quote={quote} providerName={providerName} roomName={roomName} roomPath={links.roomPath}
        searchPath={links.searchPath} />
    </CatalogueLayout>
  );
}
