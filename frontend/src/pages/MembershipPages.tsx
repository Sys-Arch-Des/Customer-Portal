import { Navigate, useParams } from 'react-router-dom';
import { ActionLink, Notice } from '../modules/bookings/ui/BookingParts';
import { useMembership, usePurchase } from '../modules/membership/hooks/useMembership';
import { paymentOutcome, usePremiumPayment } from '../modules/membership/hooks/usePremiumPayment';
import {
  ActivePremium, BuyPremium, CheckingPayment, ContinueToPayPal, PaymentNotCompleted, PremiumOffer,
} from '../modules/membership/ui/PremiumViews';
import { CatalogueLayout, Problem } from '../modules/search/ui/CatalogueLayout';
import { BookingStatusPage } from './BookingPages';

// `/membership`: the Premium offer, or the active membership (HTTP-09).
export function MembershipPage() {
  const { membership, error, retry } = useMembership();
  return (
    <CatalogueLayout>
      {error ? <Problem error={error} retry={retry} />
        : !membership ? <p role="status">Loading your membership…</p>
          : membership.membership === 'PREMIUM' ? <ActivePremium membership={membership} /> : <PremiumOffer />}
    </CatalogueLayout>
  );
}

// `/membership/buy`: starts the PayPal checkout (HTTP-10), then hands over to PayPal.
export function BuyPremiumPage() {
  const { membership, error, retry } = useMembership();
  const { purchase, problem, starting, alreadyPremium, start } = usePurchase();
  if (alreadyPremium || membership?.membership === 'PREMIUM') return <Navigate to="/membership" replace />;
  return (
    <CatalogueLayout>
      {error ? <Problem error={error} retry={retry} />
        : !membership ? <p role="status">Loading your membership…</p>
          : purchase ? <ContinueToPayPal checkoutUrl={purchase.checkoutUrl} />
            : <BuyPremium problem={problem} starting={starting} onContinue={() => void start()} />}
    </CatalogueLayout>
  );
}

// `/payments/:paymentId`: where Payment sends the browser after PayPal, for a booking (M2-42) or for Premium.
export function PaymentPage() {
  const { paymentId = '' } = useParams();
  return paymentId === 'unknown' ? <BookingStatusPage /> : <PremiumPayment key={paymentId} paymentId={paymentId} />;
}

function PremiumPayment({ paymentId }: { paymentId: string }) {
  const { result, error, checking, check } = usePremiumPayment(paymentId);
  if (result && !result.membership) return <BookingStatusPage />;
  return <CatalogueLayout active={result ? 'membership' : undefined}>{content()}</CatalogueLayout>;

  function content() {
    if (error === 'missing') {
      return (
        <Notice title="We couldn’t find this payment" role="alert"
          actions={<ActionLink to="/membership" primary>Check your membership</ActionLink>}>
          If you paid in PayPal, your membership is updated after the payment is verified.
        </Notice>
      );
    }
    if (error) return <Problem error="We couldn’t check your payment." retry={() => void check()} />;
    if (!result?.membership) return <p role="status">Checking your payment…</p>;
    const { payment, membership } = result;
    if (membership.membership === 'PREMIUM') return <ActivePremium membership={membership} />;
    const outcome = paymentOutcome(payment);
    if (outcome === 'unpaid') return <ContinueToPayPal checkoutUrl={payment.checkoutUrl!} />;
    if (outcome !== 'pending') return <PaymentNotCompleted outcome={outcome} />;
    return <CheckingPayment total={payment.baseAmount} checking={checking} onCheck={() => void check()} />;
  }
}
