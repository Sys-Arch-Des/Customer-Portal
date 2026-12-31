import { useSession } from '../../../state/session/useSession';
import { rememberCheckout } from './useRecentCheckout';
import { useLocation, useNavigate } from 'react-router-dom';
import { useCallback, useEffect, useRef, useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { checkoutService, type Order } from '../services/checkoutService';
import { useBookingUpdates } from './useBookingUpdates';
import { openPayPal } from './useQuoteHold';

export type StatusTarget = { paymentId: string } | { orderId: string };

async function orderPayment(order: Order, signal: AbortSignal) {
  if (!order.paymentId) return null;
  const payment = await checkoutService.payment(order.paymentId, signal).catch(() => null);
  return payment?.businessId === order.orderId ? payment : null;
}

async function readStatus(target: StatusTarget, signal: AbortSignal) {
  if ('orderId' in target) {
    const order = await checkoutService.order(target.orderId, signal);
    return { order, payment: await orderPayment(order, signal) };
  }
  const payment = await checkoutService.payment(target.paymentId, signal);
  const order = await checkoutService.order(payment.businessId, signal).catch(() => null);
  // Booking links the first attempt while pending, then records the verified winner.
  if (order && order.orderStatus !== 'PAYMENT_PENDING' && order.paymentId !== payment.paymentId) {
    return { order, payment: await orderPayment(order, signal) };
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
  const customer = useSession().user?.id;
  const navigate = useNavigate();
  const location = useLocation();
  const read = useCallback((signal: AbortSignal) => readStatus(target, signal), [target]);
  const view = useBookingUpdates(read);
  const { refresh, data } = view;
  const { order, payment } = data ?? {};
  useEffect(() => {
    if ('paymentId' in target && order?.orderStatus === 'PAYMENT_PENDING' && payment) {
      rememberCheckout(customer, payment.paymentId, 'return');
    }
  }, [customer, target, order, payment]);
  const [problem, setProblem] = useState('');
  const [busy, setBusy] = useState(false);
  const [requested, setRequested] = useState(false);
  const cancellation = order?.cancellationStatus ?? (order && requested ? 'REQUESTED' : null);
  const canCancel = order?.orderStatus === 'BOOKING_ACCEPTED' && !!order.bookingId &&
    ['APPROVED', 'PENDING'].includes(order.reservationStatus ?? '') && !cancellation;
  const unpaid = order?.orderStatus === 'PAYMENT_PENDING' && payment?.provider === 'PAYPAL';
  const retryable = unpaid && ['FAILED', 'EXPIRED'].includes(payment.status);
  const resumable = unpaid && payment.status === 'PAYER_ACTION_REQUIRED' && !!payment.checkoutUrl;
  const deadline = Date.parse(payment?.expiresAt ?? '');
  const [holdEnded, setHoldEnded] = useState(false);
  const holdExpired = (retryable || resumable) && (holdEnded || deadline <= Date.now());
  const canRetry = retryable && !holdExpired && Number.isFinite(deadline);
  const fx = payment?.fxQuote;
  const needsFx = location.state?.reviewFx || payment?.baseAmount?.currency === 'VND' || !!fx;
  const missingRate = resumable && needsFx && !(payment.baseAmount?.currency === 'VND' &&
    fx?.baseCurrency === 'VND' && fx.gatewayCurrency === 'USD' && Number.isFinite(fx.rate) && fx.rate > 0 &&
    payment.gatewayAmount.currency === 'USD' && payment.gatewayAmount.amount > 0);
  const canResume = resumable && !missingRate && !holdExpired && Number.isFinite(deadline);

  useEffect(() => {
    if (!canRetry && !canResume) return;
    const timer = setTimeout(() => setHoldEnded(true), Math.max(0, deadline - Date.now()));
    return () => clearTimeout(timer);
  }, [canRetry, canResume, deadline]);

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
    // A background tab can delay the expiry timer until after the next click.
    if (Date.now() >= deadline) {
      setHoldEnded(true);
      return;
    }
    setBusy(true);
    setProblem('');
    try {
      if (canResume && payment.checkoutUrl) openPayPal(payment.checkoutUrl);
      else {
        const attempt = await checkoutService.retry(order.orderId, keyFor('retry.' + payment.paymentId));
        if (attempt.orderId !== order.orderId || attempt.paymentProvider !== 'PAYPAL') throw new Error();
        const retryDeadline = Date.parse(attempt.expiresAt);
        if (!Number.isFinite(retryDeadline)) throw new Error('Invalid payment deadline');
        if (Date.now() >= Math.min(deadline, retryDeadline)) {
          setHoldEnded(true);
          return;
        }
        rememberCheckout(customer, attempt.cpPaymentId, 'created');
        if (needsFx) {
          if (!attempt.cpPaymentId) throw new Error('Missing payment ID');
          navigate('/payments/' + encodeURIComponent(attempt.cpPaymentId), { replace: true, state: { reviewFx: true } });
        } else openPayPal(attempt.checkoutUrl);
      }
    } catch (error) {
      if (error instanceof HttpError && error.error.code === 'QUOTE_EXPIRED') setHoldEnded(true);
      else setProblem('Couldn’t open PayPal. Check the payment status before trying again.');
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

  return { ...view, order, payment, missingRate, problem, busy, canResume, canRetry, holdExpired, canCancel, cancellation, pay, cancel };
}
