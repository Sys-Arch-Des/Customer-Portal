import type { Quote } from '../services/bookingService';
import { useQuoteHold } from '../hooks/useQuoteHold';
import { Action, ActionLink, Details, Notice } from './BookingParts';
import { holdTime, money, party, roomCount, stayDates } from './format';
import { useExchangeRate } from '../../payments/hooks/useExchangeRate';
import { Converted, convert, rateText } from '../../payments/ui/Converted';

interface QuoteHoldProps {
  quote: Quote;
  providerName: string;
  roomName: string;
  roomPath: string;
  searchPath: string;
}

/** "Review your room hold" (quote), "Review your member price" (quote-premium) and the expired hold (Figma M2-09). */
export function QuoteHold({ quote, providerName, roomName, roomPath, searchPath }: QuoteHoldProps) {
  const { expired, problem, starting, checkout, choose, choosing, providers, paypal, release, released, hasOrder } = useQuoteHold(quote);
  const until = holdTime(quote.expiresAt);
  const member = quote.discountAmount.amount > 0;
  const rate = useExchangeRate();
  // PayPal charges USD (D28): the estimate is replaced by the locked amount on the payment page.
  const converted = quote.totalAmount.currency === 'USD' ? null : convert(quote.totalAmount, rate);
  const withTotal = (value: typeof quote.totalAmount) => <>{money(value)}<Converted value={value} /></>;

  if (hasOrder) {
    return <Notice title="Checkout has already started" role="status"
      actions={<ActionLink to="/bookings" primary>My bookings</ActionLink>}>
      This room hold is already linked to an order. Check your booking and payment status.
    </Notice>;
  }

  if (released) {
    return <Notice title="Release requested" role="status" actions={<>
      <ActionLink to={roomPath} primary>Back to room</ActionLink>
      <ActionLink to={searchPath}>Find a stay</ActionLink>
    </>}>
      We’ve asked the property to release your room hold.
    </Notice>;
  }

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
  if (providers) {
    const total = money(quote.totalAmount);
    const reasons: Record<string, string> = {
      AMOUNT_BELOW_MINIMUM: 'This total is below the minimum payment amount.',
      CURRENCY_NOT_SUPPORTED: 'No provider accepts this currency.',
      COUNTRY_NOT_SUPPORTED: 'No provider is available for this country.',
    };
    return <>
      <header className="stay-intro bk-intro">
        <span>Checkout</span><h1>Choose how to pay</h1>
        <p>Review your stay and choose a payment provider.</p>
      </header>
      <div className="bk-columns">
        <div className="bk-single">
          {paypal ? <>
            <fieldset className="bk-options">
              <legend>Payment options</legend>
              <label><input type="radio" name="provider" value="PAYPAL" defaultChecked />
                <span className="bk-option-name">PayPal<span className="bk-option-note">Pay once in USD</span></span>
                <span className="bk-option-amount">
                  <strong>{converted ? '≈ ' + money(converted) : total}</strong>
                  {converted ? <span className="money-converted">{total}</span> : <Converted value={quote.totalAmount} />}
                </span>
              </label>
            </fieldset>
            <Notice title="Amount due with PayPal" actions={
              <Action primary loading={starting} onPress={() => void checkout()}>
                {starting ? 'Preparing payment…' : quote.totalAmount.currency === 'USD'
                  ? 'Continue to PayPal' : 'Review PayPal amount'}
              </Action>
            }>
              {converted && rate
                ? <>PayPal charges about {money(converted)} for {total} ({rateText(rate)}). The exact USD amount is
                  shown next, before you open PayPal. Pay by {until}.</>
                : quote.totalAmount.currency === 'USD'
                  ? <>Pay {total} by {until}.</>
                  : <>PayPal charges this {total} total in USD. The exact amount is shown before you open PayPal. Pay
                    by {until}.</>}
              {' '}You’ll return here after PayPal to check your payment status.
            </Notice>
          </> : <Notice title="No payment options available" tone="warning" actions={
            <Action onPress={() => void release()} loading={starting}>Release room hold</Action>
          }>
            {reasons[providers.unavailableReason ?? ''] ?? 'We can’t accept payment for this quote.'}
          </Notice>}
          {problem && <div className="bk-problem" role="alert">{problem}</div>}
        </div>
        <Details title="Your stay" rows={[
          ['Property', providerName], ['Room', roomName], ['Guests', party(quote.adults, quote.children)],
          ['Rooms', quote.quantity], ['Stay', dates], ['Total for your stay', withTotal(quote.totalAmount)],
        ]} />
      </div>
    </>;
  }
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
            ['Total with discount', withTotal(quote.totalAmount)],
          ]} />
          : <Details title="Your stay" rows={[
            ['Property', providerName],
            ['Room', roomName + ' · ' + party(quote.adults, quote.children)],
            ['Dates', dates],
            ['Quoted total', withTotal(quote.totalAmount)],
          ]} />}
        {problem && <div className="bk-problem" role="alert">{problem}</div>}
        <Notice title={'Room held until ' + until} tone="warning" actions={<>
          <Action primary loading={choosing || starting} onPress={choose}>
            {choosing ? 'Loading payment options…' : 'Continue to checkout'}
          </Action>
          <Action loading={starting || choosing} onPress={() => void release()}>Release room hold</Action>
        </>}>
          {member
            ? 'The discounted price is included in this quote.'
            : 'Pay before the hold expires. The property will confirm the reservation after payment verification.'}
        </Notice>
      </div>
    </>
  );
}
