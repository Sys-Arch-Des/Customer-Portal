import { useCallback, useEffect, useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { membershipService, type Membership, type Purchase } from '../services/membershipService';
import { rememberMembership } from './usePremiumBadge';

//HTTP-09: the caller's own membership
export function useMembership() {
  const [membership, setMembership] = useState<Membership | null>(null);
  const [error, setError] = useState('');
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const request = new AbortController();
    membershipService.current(request.signal).then(current => {
      if (request.signal.aborted) return;
      rememberMembership(current);
      setMembership(current);
    }).catch(() => {
      if (!request.signal.aborted) setError('We couldn’t load your membership.');
    });
    return () => request.abort();
  }, [attempt]);

  const retry = useCallback(() => {
    setError('');
    setAttempt(count => count + 1);
  }, []);

  return { membership, error, retry };
}

function purchaseProblem(cause: unknown) {
  if (!(cause instanceof HttpError)) return 'We couldn’t reach RoomScanner. Check your connection and try again.';
  if (cause.error.code === 'PAYMENT_ATTEMPT_IN_PROGRESS') {
    return 'We’re still checking your last payment. Try again in a moment.';
  }
  if (cause.status === 503) return 'Checkout is temporarily unavailable. Try again in a moment.';
  return cause.error.message || 'Checkout couldn’t be started.';
}

//HTTP-10: opens the PayPal checkout for one year of Premium
export function usePurchase() {
  const [purchase, setPurchase] = useState<Purchase | null>(null);
  const [problem, setProblem] = useState('');
  const [starting, setStarting] = useState(false);
  const [alreadyPremium, setAlreadyPremium] = useState(false);

  const start = useCallback(async () => {
    setStarting(true);
    setProblem('');
    try {
      setPurchase(await membershipService.purchase());
    } catch (cause) {
      if (cause instanceof HttpError && cause.error.code === 'PREMIUM_ALREADY_ACTIVE') setAlreadyPremium(true);
      else setProblem(purchaseProblem(cause));
    } finally {
      setStarting(false);
    }
  }, []);

  return { purchase, problem, starting, alreadyPremium, start };
}
