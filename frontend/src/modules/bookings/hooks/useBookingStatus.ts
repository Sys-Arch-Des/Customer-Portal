import { useCallback, useEffect, useRef, useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { checkoutService, type Order, type Payment } from '../services/checkoutService';
import { useBookingUpdates } from './useBookingUpdates';
import { openPayPal } from './useQuoteHold';

export type StatusTarget = { paymentId: string } | { orderId: string };

async function readStatus(target: StatusTarget, signal: AbortSignal) {
  let order: Order | null;
  let payment: Payment | null;
  if ('paymentId' in target) {
    payment = await checkoutService.payment(target.paymentId, signal);
    order = await checkoutService.order(payment.businessId, signal).catch(() => null);
  } else {
    order = await checkoutService.order(target.orderId, signal);
    payment = order.paymentId ? await checkoutService.payment(order.paymentId, signal).catch(() => null) : null;
    if (payment?.businessId !== order.orderId) payment = null;
  }
  return { order, payment };
}

// Each attempt has its own key. A timeout or a reload must resume the same mutation.
function keyFor(scope: string) {
  const name = 'rs.' + scope;
  const key = sessionStorage.getItem(name) ?? crypto.randomUUID();
  sessionStorage.setItem(name, key);
  return key;
}

export function useBookingStatus(target: StatusTarget) {
  const read = useCallback((signal: AbortSignal) => readStatus(target, signal), [target]);
  const view = useBookingUpdates(read);
  const { refresh, data } = view;
  const { order, payment } = data ?? {};
  const [problem, setProblem] = useState('');
  const [busy, setBusy] = useState(false);
  const [requested, setRequested] = useState(false);
  const cancellation = order?.cancellationStatus ?? (order && requested ? 'REQUESTED' : null);
  const canCancel = order?.orderStatus === 'BOOKING_ACCEPTED' && !!order.bookingId &&
    ['APPROVED', 'PENDING'].includes(order.reservationStatus ?? '') && !cancellation;
  const unpaid = order?.orderStatus === 'PAYMENT_PENDING' && payment?.provider === 'PAYPAL';
  const canRetry = unpaid && ['FAILED', 'EXPIRED'].includes(payment.status);
  const canResume = unpaid && payment.status === 'PAYER_ACTION_REQUIRED' && !!payment.checkoutUrl &&
    (!payment.expiresAt || Date.parse(payment.expiresAt) > Date.now());

  // A capture can settle before the first reservation push, or without one if it fails.
  const awaitingPayment = !!payment && (['CREATED', 'PAYMENT_PENDING', 'REFUND_PENDING'].includes(payment.status)
    || (payment.status === 'PAYER_ACTION_REQUIRED' && !payment.checkoutUrl)
    || (payment.status === 'SUCCEEDED' && ['PAYMENT_PENDING', 'PAYMENT_VERIFIED', 'BOOKING_SUBMISSION_PENDING']
      .includes(order?.orderStatus ?? '')));
  // A PP refusal can leave the reservation unchanged, so there may be no booking push.
  // Read the decision via HTTP-21. Replaying HTTP-22 would only repeat the acknowledgement.
  const waiting = awaitingPayment || cancellation === 'REQUESTED';
  const remaining = useRef(12);
  useEffect(() => {
    if (!waiting || view.loading || remaining.current <= 0) return;
    // Start the next delay after each read so a slow response is never cancelled by the timer.
    const timer = setTimeout(() => {
      remaining.current--;
      refresh();
    }, 5000);
    return () => clearTimeout(timer);
  }, [waiting, view.loading, refresh]);

  async function pay() {
    if (busy || !payment || !order || (!canRetry && !canResume)) return;
    setBusy(true);
    setProblem('');
    try {
      if (canResume && payment.checkoutUrl) openPayPal(payment.checkoutUrl);
      else {
        const attempt = await checkoutService.retry(order.orderId, keyFor('retry.' + payment.paymentId));
        if (attempt.orderId !== order.orderId || attempt.paymentProvider !== 'PAYPAL') throw new Error();
        openPayPal(attempt.checkoutUrl);
      }
    } catch (error) {
      setProblem(error instanceof HttpError && error.error.code === 'QUOTE_EXPIRED'
        ? 'Your room hold expired. Find a stay to request a new quote.'
        : 'Couldn’t open PayPal. Check the payment status before trying again.');
    } finally {
      setBusy(false);
    }
  }

  async function cancel() {
    if (!canCancel || !order?.bookingId || busy) return;
    setBusy(true);
    setProblem('');
    try {
      const result = await checkoutService.cancel(order.bookingId, keyFor('cancel.' + order.orderId));
      if (result.bookingId !== order.bookingId || result.cancellationStatus !== 'REQUESTED') throw new Error();
      remaining.current = 12;
      setRequested(true);
      refresh();
    } catch {
      setProblem('We couldn’t confirm the cancellation request. Check the latest status before trying again.');
    } finally {
      setBusy(false);
    }
  }

  return { ...view, order, payment, problem, busy, canResume, canRetry, canCancel, cancellation, pay, cancel };
}
