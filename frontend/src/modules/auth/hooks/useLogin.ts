import { useLayoutEffect, useRef, useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { useSession } from '../../../state/session/useSession';
import { authService, type LoginInput } from '../services/authService';
import { normalizePhone, validateLogin } from './authValidation';

export function useLogin() {
  const { beginSignIn, signIn } = useSession();
  const pending = useRef<AbortController | null>(null);
  const [isSubmitting, setIsSubmitting] = useState(false);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [error, setError] = useState('');
  const [errorCode, setErrorCode] = useState('');
  // Epoch milliseconds (device clock) when a 423 ACCOUNT_LOCKED ends, or null when unknown or not locked.
  const [lockedUntil, setLockedUntil] = useState<number | null>(null);
  // The server's unlock instant, shown as "Try again at"; correct even when the device clock is off.
  const [unlockAt, setUnlockAt] = useState<number | null>(null);

  useLayoutEffect(() => () => {
    pending.current?.abort();
    pending.current = null;
  }, []);

  function clearError() {
    setError('');
    setErrorCode('');
    setLockedUntil(null);
    setUnlockAt(null);
  }

  async function submit(input: LoginInput) {
    if (pending.current) return;

    const credentials = input.identifier.startsWith('+')
      ? { ...input, identifier: normalizePhone(input.identifier) }
      : input;
    const validationErrors = validateLogin(credentials);
    setFieldErrors(validationErrors);
    clearError();
    if (Object.keys(validationErrors).length > 0) return;

    const attempt = beginSignIn();
    pending.current = attempt;
    setIsSubmitting(true);
    try {
      const tokens = await authService.login(credentials, attempt.signal);
      // A response can already be queued when the request is cancelled.
      if (attempt.signal.aborted) return;
      const { customerId, role } = tokens.customer;
      signIn({ id: customerId, role }, tokens);
    } catch (failure) {
      if (attempt.signal.aborted) return;
      if (failure instanceof HttpError) {
        if (failure.status === 423 || failure.error.code === 'ACCOUNT_LOCKED') {
          setErrorCode('ACCOUNT_LOCKED');
          const { deadline, unlockAt } = lockTimes(failure);
          setLockedUntil(deadline);
          setUnlockAt(unlockAt);
          return;
        }
        setErrorCode(failure.status >= 500 ? 'SIGN_IN_UNAVAILABLE' : failure.error.code);
        const fields = failure.error.fieldErrors ?? [];
        const matched = fields.filter(({ field }) => field === 'identifier' || field === 'password');
        setFieldErrors(Object.fromEntries(matched.map(({ field, message }) => [field, message])));
        if (matched.length === 0 || matched.length !== fields.length) setError(failure.message);
      } else {
        setErrorCode('SIGN_IN_UNAVAILABLE');
        setError('Could not sign in. Please try again.');
      }
    } finally {
      if (pending.current === attempt) {
        pending.current = null;
        setIsSubmitting(false);
      }
    }
  }

  return { submit, isSubmitting, fieldErrors, error, errorCode, lockedUntil, unlockAt, clearError };
}

/** Count down on the device clock and display the server's unlock instant. */
function lockTimes(failure: HttpError) {
  const now = Date.now();
  const serverNow = failure.serverTimeMs ?? now;
  const until = Date.parse(failure.error.lockedUntil ?? '');
  const delay = failure.retryAfterSeconds === undefined
    ? until - serverNow
    : failure.retryAfterSeconds * 1000;
  if (!Number.isFinite(delay)) return { deadline: null, unlockAt: null };
  return {
    deadline: now + delay,
    unlockAt: Number.isFinite(until) ? until : serverNow + delay,
  };
}
