import type { Quote } from '../services/bookingService';
import { useQuoteHold } from '../hooks/useQuoteHold';
import { Action, ActionLink, Details, Notice } from './BookingParts';
import { holdTime, money, party, roomCount, stayDates } from './format';

interface QuoteHoldProps {
  quote: Quote;
  providerName: string;
  roomName: string;
  roomPath: string;
  searchPath: string;
}

/** "Review your room hold" (quote), "Review your member price" (quote-premium) and the expired hold (Figma M2-09). */
export function QuoteHold({ quote, providerName, roomName, roomPath, searchPath }: QuoteHoldProps) {
  const { expired, problem, starting, checkout } = useQuoteHold(quote);
  const until = holdTime(quote.expiresAt);
  const member = quote.discountAmount.amount > 0;

  if (expired) {
    return (
      <>
        <header className="stay-intro bk-intro">
          <h1>Your room hold expired</h1>
          <p>{providerName} · {roomName}</p>
        </header>
        <Notice title="Request a new quote" tone="warning" role="status" actions={<>
          <ActionLink to={roomPath} primary>Check availability</ActionLink>
          <ActionLink to={searchPath}>Back to search</ActionLink>
        </>}>
          This price and room hold ended at {until}. Check current availability before starting a new payment.
        </Notice>
      </>
    );
  }

  const dates = stayDates(quote.checkIn, quote.checkOut);
  return (
    <>
      <header className="stay-intro bk-intro">
        <h1>{member ? 'Review your member price' : 'Review your room hold'}</h1>
        <p>{providerName} · {roomName}{member ? ' · Active Premium' : ''}</p>
      </header>
      <div className="bk-single bk-single--wide">
        {member
          ? <Details title="Your quote" rows={[
            ['Rooms and guests', roomCount(quote.quantity) + ' · ' + party(quote.adults, quote.children)],
            ['Stay', dates],
            ['Room subtotal', money(quote.subtotalAmount)],
            ['Premium discount', money(quote.discountAmount, '−')],
            ['Total with discount', money(quote.totalAmount)],
          ]} />
          : <Details title="Your stay" rows={[
            ['Property', providerName],
            ['Room', roomName + ' · ' + party(quote.adults, quote.children)],
            ['Dates', dates],
            ['Quoted total', money(quote.totalAmount)],
          ]} />}
        {problem && <div className="bk-problem" role="alert">{problem}</div>}
        <Notice title={'Room held until ' + until} tone="warning" actions={<>
          <Action primary loading={starting} onPress={() => void checkout()}>
            {starting ? 'Opening checkout…' : 'Continue to checkout'}
          </Action>
          <ActionLink to={roomPath}>Back to room</ActionLink>
        </>}>
          {member
            ? 'The discounted price is included in this quote.'
            : 'Pay before the hold expires. The property will confirm the reservation after payment verification.'}
        </Notice>
      </div>
    </>
  );
}
