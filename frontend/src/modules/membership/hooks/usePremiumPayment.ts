import { useCallback, useEffect, useRef, useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { membershipService, type Membership, type Payment } from '../services/membershipService';
import { rememberMembership } from './usePremiumBadge';

export type PaymentOutcome = 'pending' | 'unpaid' | 'declined' | 'cancelled' | 'expired' | 'returned';

const POLL_MS = 3000;
const MAX_POLLS = 20;

//What the page shows for a payment status. A status it does not know stays pending, never paid.
export function paymentOutcome({ status, failureCode, checkoutUrl }: Payment): PaymentOutcome {
  if (status === 'FAILED') return failureCode === 'PAYER_CANCELLED' ? 'cancelled' : 'declined';
  if (status === 'EXPIRED') return 'expired';
  if (/^(REFUND|VOID)/.test(status)) return 'returned';
  if (status === 'PAYER_ACTION_REQUIRED' && checkoutUrl) return 'unpaid';
  return 'pending';
}

/* The page PayPal returns to. It reads the payment (HTTP-29) and the membership (HTTP-09) until the payment ends or
 * Premium is active: a verified payment activates Premium a moment later, through an event.
 */
export function usePremiumPayment(paymentId: string) {
  const [result, setResult] = useState<{ payment: Payment; membership: Membership | null } | null>(null);
  const [error, setError] = useState<'missing' | 'failed' | null>(null);
  const [checking, setChecking] = useState(false);
  const request = useRef<AbortController | null>(null);
  const timer = useRef<ReturnType<typeof setTimeout>>(undefined);

  const check = useCallback(async (polls = 0) => {
    clearTimeout(timer.current);
    request.current?.abort();
    const { signal } = (request.current = new AbortController());
    setChecking(true);
    try {
      const payment = await membershipService.payment(paymentId, signal);
      const membership = payment.businessType === 'MEMBERSHIP' ? await membershipService.current(signal) : null;
      if (signal.aborted) return;
      if (membership) rememberMembership(membership);
      setResult({ payment, membership });
      setError(null);
      const waiting = membership?.membership === 'STANDARD'
        && ['pending', 'unpaid'].includes(paymentOutcome(payment));
      if (waiting && polls < MAX_POLLS) timer.current = setTimeout(() => void check(polls + 1), POLL_MS);
    } catch (cause) {
      if (signal.aborted) return;
      setError(cause instanceof HttpError && (cause.status === 404 || cause.status === 400) ? 'missing' : 'failed');
    } finally {
      if (!signal.aborted) setChecking(false);
    }
  }, [paymentId]);

  useEffect(() => {
    void check();
    return () => {
      clearTimeout(timer.current);
      request.current?.abort();
    };
  }, [check]);

  return { result, error, checking, check };
}
