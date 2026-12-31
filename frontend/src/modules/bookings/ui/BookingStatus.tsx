import { useState } from 'react';
import { useBookingStatus, type StatusTarget } from '../hooks/useBookingStatus';
import { Action, ActionLink, Details, Notice } from './BookingParts';
import { money, party, stayDates, statusLabel } from './format';
import type { Payment } from '../services/checkoutService';
import { Converted, rateText } from '../../payments/ui/Converted';

const headlines: Record<string, string> = {
  SUCCEEDED: 'Payment received',
  FAILED: 'Your payment failed',
  EXPIRED: 'Your payment window expired',
  PAYER_ACTION_REQUIRED: 'Continue to PayPal',
  CAPTURED_HELD: 'Your payment is held',
  REFUNDED: 'Your payment was refunded',
  REFUND_PENDING: 'Your refund is pending',
  REFUND_FAILED: 'Your refund failed',
  VOIDED: 'Payment voided',
};

function refusalMessage(code?: string | null) {
  switch (code) {
    case 'BOOKING_NOT_CANCELLABLE': return 'This reservation can no longer be cancelled.';
    case 'NOT_BOOKING_OWNER': return 'The property could not verify that this reservation belongs to your account.';
    case 'BOOKING_NOT_FOUND': return 'The property could not find this reservation.';
    default: return 'The property declined your cancellation request. Contact the property for details.';
  }
}

export function BookingStatus({ target }: { target: StatusTarget }) {
  const view = useBookingStatus(target);
  const [confirm, setConfirm] = useState(false);
  const { order, payment, loading, failed, refresh, busy, canCancel, cancellation } = view;
  const back = <ActionLink to="/bookings">My bookings</ActionLink>;
  if (failed) return <Notice role="alert" tone="danger" title="We couldn’t verify this status"
    actions={<><Action onPress={refresh}>Check status</Action>{back}</>}>
    Check your bookings before starting another payment.
  </Notice>;
  if (!view.data) return <p role="status">Checking status…</p>;

  const returned = order?.customerReturnStatus ?? payment?.customerReturnStatus;
  const headline = payment && (payment.status !== 'PAYER_ACTION_REQUIRED' || view.canResume)
    ? headlines[payment.status] : undefined;
  const rejectedCapture = order?.orderStatus === 'BOOKING_REJECTED' &&
    (payment?.status === 'SUCCEEDED' || payment?.status === 'CAPTURED_HELD');
  const paymentTitle = rejectedCapture ? 'Booking rejected' : view.holdExpired ? 'Your room hold expired' : headline ?? 'We’re checking your payment';
  const title = 'orderId' in target ? 'Booking details' : paymentTitle;
  return <>
    <header className="stay-intro bk-intro">
      <span>{'paymentId' in target ? 'Payment status' : 'My bookings'}</span>
      <h1>{title}</h1>
      {payment?.failureMessage && <p role="alert">{payment.failureMessage}</p>}
    </header>
    <div className="bk-columns">
      <div className="bk-single" aria-live="polite">
        <Details title="Order details" rows={[
          ['Order', statusLabel(order?.orderStatus, 'Unavailable')],
          ['Reservation', statusLabel(order?.reservationStatus, order ? 'Not created' : 'Unavailable')],
          ['Payment', statusLabel(payment?.status, 'Unavailable')],
          ['Return payment', statusLabel(returned)],
          ['Cancellation', statusLabel(cancellation, order ? 'No request recorded' : 'Unavailable')],
        ]} />
        {(!order || !payment) && <p role="alert">Some details are unavailable. Check status again.</p>}
        {rejectedCapture && <Notice title="We’re checking your payment" tone="warning">
          Please don’t pay again. Contact support with your order ID if you need help.
        </Notice>}
        {view.holdExpired ? <Notice title="Check availability again" tone="warning"
          actions={<ActionLink to="/search" primary>Get a new quote</ActionLink>}>
          The payment window has closed. Search again for current room prices.
        </Notice> : payment && !headline && <Notice title="Wait for verification" tone="warning">
          Avoid making another payment while we check this attempt.
        </Notice>}
        {cancellation === 'REQUESTED' && !order?.reservationStatus?.startsWith('CANCELLED') &&
          <Notice title="Cancellation request sent" role="status">
            The property still needs to confirm. A return payment is tracked separately.
          </Notice>}
        {cancellation === 'REFUSED' &&
          <Notice title="Cancellation declined" role="alert" tone="warning">
            {refusalMessage(order?.refusalCode)}
          </Notice>}
        {view.problem && <div role="alert" className="bk-problem">{view.problem}</div>}
        {view.canResume && payment?.fxQuote && <Notice title="Review your PayPal payment">
          <PaymentAmount payment={payment} />
        </Notice>}
        {view.missingRate && !view.holdExpired && <Notice title="Payment amount unavailable" tone="warning">
          Check status to reload the locked exchange rate before opening PayPal.
        </Notice>}
        {confirm && canCancel ? <Notice tone="warning" title="Request cancellation?" actions={<>
          <Action loading={busy || loading} onPress={() => void view.cancel()}>Send cancellation request</Action>
          <Action loading={busy} onPress={() => setConfirm(false)}>Keep booking</Action>
        </>}>
          Your reservation stays in place until the property accepts your request.
        </Notice> : <div className="bk-actions">
          {(view.canResume || view.canRetry) && <Action primary loading={busy || loading} onPress={() => void view.pay()}>
            {view.canResume ? 'Open PayPal' : 'Try PayPal again'}
          </Action>}
          {canCancel && <Action onPress={() => setConfirm(true)}>Request cancellation</Action>}
          <Action onPress={refresh} loading={loading || busy}>Check status</Action>
          {back}
        </div>}
      </div>
      <Details title="Your stay" rows={[
        ['Property', order?.providerName || 'Not provided'],
        ['Room', order?.roomName || 'Not provided'],
        ['Stay', order ? stayDates(order.checkIn, order.checkOut) : 'Unavailable'],
        ['Rooms', order?.quantity ?? 'Unavailable'],
        ['Guests', order ? party(order.adults, order.children) : 'Unavailable'],
        ['Payment amount', payment ? <PaymentAmount payment={payment} /> : 'Unavailable'],
        ['Order ID', order?.orderId ?? payment?.businessId],
      ]} />
    </div>
  </>;
}

const CHARGED = ['SUCCEEDED', 'CAPTURED_HELD', 'REFUND_PENDING', 'REFUNDED', 'REFUND_FAILED'];

/**
 * The stay total in the room currency and, for a converted attempt, the USD PayPal charges at its locked rate
 * (D28): "1,143,000 VND · Charged US$45.00 · 1 USD = 25,400 VND". "Charged" only once PayPal took the money.
 */
function PaymentAmount({ payment }: { payment: Payment }) {
  const fx = payment.fxQuote;
  if (fx && payment.baseAmount) {
    return <>{money(payment.baseAmount)}
      <span className="money-converted">{CHARGED.includes(payment.status) ? 'Charged' : 'PayPal amount'}{' '}
        {money(payment.gatewayAmount)} · {rateText({
        rate: fx.rate, baseCurrency: fx.gatewayCurrency, currency: fx.baseCurrency, source: fx.source })}</span></>;
  }
  return <>{money(payment.gatewayAmount)}<Converted value={payment.gatewayAmount} /></>;
}
