import type { ReactNode } from 'react';
import { openPayPal } from '../../bookings/hooks/useQuoteHold';
import { Action, ActionLink, Details, Notice } from '../../bookings/ui/BookingParts';
import { money } from '../../bookings/ui/format';
import { Converted } from '../../payments/ui/Converted';
import type { PaymentOutcome } from '../hooks/usePremiumPayment';
import type { Membership, Money } from '../services/membershipService';
import './membership.css';

//Contract HTTP-10: the annual price. The server charges its own price and never reads this one.
export const PREMIUM_PRICE: Money = { amount: 10000, currency: 'USD' };

const BENEFITS = [
  ['Member room offers', 'See eligible prices from participating properties.'],
  ['Regional events', 'Explore events and save favourites for your next trip.'],
  ['Stay suggestions', 'Get suggestions for saved events when they become available.'],
];

function day(instant: string | null) {
  return instant ? new Intl.DateTimeFormat('en-GB', { dateStyle: 'medium', timeZone: 'Asia/Ho_Chi_Minh' })
    .format(new Date(instant)) : '';
}

function Intro({ title, children }: { title: string; children: ReactNode }) {
  return <header className="stay-intro bk-intro"><h1>{title}</h1><p>{children}</p></header>;
}

//RoomScanner Premium": the offer for a Standard customer
export function PremiumOffer() {
  return (
    <>
      <Intro title="RoomScanner Premium">An annual membership for travellers who want more from each stay.</Intro>
      <div className="bk-columns">
        <section className="premium-list">
          <h2>Included with Premium</h2>
          <ul>{BENEFITS.map(([name, text]) => <li key={name}><h3>{name}</h3><p>{text}</p></li>)}</ul>
        </section>
        <Details title="Annual membership" rows={[
          ['Your plan', 'Standard'],
          ['Price', <>{money(PREMIUM_PRICE) + ' / year'}<Converted value={PREMIUM_PRICE} suffix=" / year" /></>],
          ['Renewal', 'One-time purchase'],
        ]}><ActionLink to="/membership/buy" primary>Get Premium</ActionLink></Details>
      </div>
    </>
  );
}

//"Buy Premium": PayPal is the only provider (D4).
export function BuyPremium({ problem, starting, onContinue }: {
  problem: string;
  starting: boolean;
  onContinue: () => void;
}) {
  return (
    <>
      <Intro title="Buy Premium">One year of Premium access with a single payment.</Intro>
      <div className="bk-columns">
        <section className="premium-list">
          <h2>Payment options</h2>
          <ul>
            <li>
              <div className="premium-option">
                <h3>PayPal</h3><strong>{money(PREMIUM_PRICE)}</strong><Converted value={PREMIUM_PRICE} />
              </div>
              <p>Pay in USD · One-time membership purchase</p>
              <span className="premium-selected">Selected</span>
              {problem && <div className="bk-problem" role="alert">{problem}</div>}
              <Action primary loading={starting} onPress={onContinue}>
                {starting ? 'Opening checkout…' : 'Continue to PayPal'}
              </Action>
            </li>
          </ul>
          <Notice title="Payment availability">Your PayPal payment is charged in USD. Premium does not renew
            automatically.</Notice>
        </section>
        <Details title="Purchase summary" rows={[
          ['Plan', 'Premium annual'],
          ['Total', <>{money(PREMIUM_PRICE)}<Converted value={PREMIUM_PRICE} /></>],
          ['Current plan', 'Standard'],
        ]} />
      </div>
    </>
  );
}

//"Continue to PayPal": the checkout is open and waits for the customer.
export function ContinueToPayPal({ checkoutUrl }: { checkoutUrl: string }) {
  return (
    <>
      <Intro title="Continue to PayPal">Review the membership purchase in PayPal and return here.</Intro>
      <Notice title="Annual Premium purchase" actions={<>
        <Action primary onPress={() => openPayPal(checkoutUrl)}>Open PayPal</Action>
        <ActionLink to="/membership">Back to membership</ActionLink>
      </>}>PayPal will show the final payment details before you confirm.</Notice>
    </>
  );
}

//"We’re checking your payment": nothing here says paid until the server does.
export function CheckingPayment({ total, checking, onCheck }: {
  total: Money;
  checking: boolean;
  onCheck: () => void;
}) {
  return (
    <>
      <Intro title="We’re checking your payment">
        Your current plan is Standard while payment verification is in progress.
      </Intro>
      <div className="bk-single bk-single--wide">
        <Details title="Purchase status" rows={[
          ['Plan', 'Premium annual'],
          ['Payment', 'Verification pending'],
          ['Total', money(total)],
          ['Current access', 'Standard'],
        ]} />
        <Notice title="Wait for confirmation" tone="warning" role="status"
          actions={<Action primary loading={checking} onPress={onCheck}>Check status</Action>}>
          We’ll update your membership after payment is verified.
        </Notice>
      </div>
    </>
  );
}

const UNPAID: Record<Exclude<PaymentOutcome, 'pending' | 'unpaid'>, [string, string, string]> = {
  declined: ['Premium payment was declined', 'Payment provider could not complete this payment',
    'Try again with another payment method in PayPal, or return to membership.'],
  cancelled: ['Premium payment was cancelled', 'You left PayPal before paying', 'You were not charged.'],
  expired: ['Premium checkout expired', 'This checkout is no longer open', 'Start a new checkout to buy Premium.'],
  returned: ['Premium payment was returned', 'This payment did not start a membership',
    'PayPal shows the refund when it is complete.'],
};

//"Premium payment was declined", and the other ways a payment ends without Premium.
export function PaymentNotCompleted({ outcome }: { outcome: keyof typeof UNPAID }) {
  const [title, reason, next] = UNPAID[outcome];
  return (
    <>
      <Intro title={title}>Your account is still on Standard.</Intro>
      <Notice title={reason} tone="danger" role="alert" actions={<>
        <ActionLink to="/membership/buy" primary>Try again</ActionLink>
        <ActionLink to="/membership">Back to membership</ActionLink>
      </>}>{next}</Notice>
    </>
  );
}

//"Your Premium membership", with the events and offers that come with it.
export function ActivePremium({ membership }: { membership: Membership }) {
  return (
    <>
      <Intro title="Your Premium membership">Premium access is active.</Intro>
      <div className="bk-single bk-single--wide">
        <Notice title="Explore regional events" tone="success" actions={<>
          <ActionLink to="/events" primary>Browse events</ActionLink>
          <ActionLink to="/events/favourites">View favourites</ActionLink>
          <ActionLink to="/search">Member room offers</ActionLink>
        </>}>
          Save events in Vietnam or the United States and plan a stay around them.
        </Notice>
        <Details title="Membership details" rows={[
          ['Plan', 'Premium annual'],
          ['Status', 'Active'],
          ['Started', day(membership.startsAt)],
          ['Access until', day(membership.premiumUntil)],
          ['Amount paid', membership.amountPaid ? money(membership.amountPaid) : ''],
        ]} />
      </div>
    </>
  );
}
