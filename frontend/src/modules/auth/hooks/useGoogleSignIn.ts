import { useEffect, useRef, useState } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import { googleRedirectUri } from '../../../shared/config/google';
import { HttpError } from '../../../shared/http/httpClient';
import { useSession } from '../../../state/session/useSession';
import {
  authService, needsGoogleRegistration, type GoogleProfileInput, type GoogleRegistrationRequired,
} from '../services/authService';
import { normalizePhone, validateGoogleProfile } from './authValidation';
import { readGoogleCallback, takeGoogleState } from './googleAuth';

const EDITABLE_FIELDS = new Set(['phone', 'countryOfResidence', 'birthday', 'passportNumber']);
const ENDS_REGISTRATION = new Set(['GOOGLE_REGISTRATION_EXPIRED', 'EMAIL_ALREADY_IN_USE', 'GOOGLE_ACCOUNT_ALREADY_REGISTERED']);

type Step =
  | { kind: 'exchanging' }
  | { kind: 'profile'; registration: GoogleRegistrationRequired }
  | { kind: 'failed'; message: string };

/** HTTP-04 on the `/auth/google/callback` page: exchange the code, then sign in or ask for the missing details. */
export function useGoogleSignIn() {
  const { search } = useLocation();
  const navigate = useNavigate();
  const { beginSignIn, signIn } = useSession();
  const started = useRef(false);
  const mounted = useRef(true);
  const pending = useRef<AbortController | null>(null);
  const [step, setStep] = useState<Step>({ kind: 'exchanging' });
  const [isSubmitting, setIsSubmitting] = useState(false);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [formError, setFormError] = useState('');

  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  useEffect(() => {
    const timer = window.setTimeout(() => {
      if (started.current) return;
      started.current = true;
      const callback = readGoogleCallback(search, takeGoogleState());
      navigate('/auth/google/callback', { replace: true }); // keep the code out of the address bar and history
      if ('error' in callback) {
        setStep({ kind: 'failed', message: callback.error });
        return;
      }
      const attempt = beginSignIn();
      pending.current = attempt;
      authService.googleExchange(callback.code, googleRedirectUri(), attempt.signal)
        .then((result) => {
          if (attempt.signal.aborted || !mounted.current) return;
          if (needsGoogleRegistration(result)) {
            setStep({ kind: 'profile', registration: result });
          } else {
            signIn({ id: result.customer.customerId, role: result.customer.role }, result);
          }
        })
        .catch((failure: unknown) => {
          if (attempt.signal.aborted || !mounted.current) return;
          setStep({ kind: 'failed', message: messageFor(failure) });
        })
        .finally(() => {
          if (pending.current === attempt) pending.current = null;
        });
    }, 0);
    return () => window.clearTimeout(timer);
  }, [search, navigate, beginSignIn, signIn]);

  async function completeProfile(input: GoogleProfileInput) {
    if (step.kind !== 'profile' || pending.current) return;
    const profile = { ...input, phone: normalizePhone(input.phone) };
    const errors = validateGoogleProfile(profile);
    setFieldErrors(errors);
    setFormError('');
    if (Object.keys(errors).length > 0) return;

    const attempt = beginSignIn();
    pending.current = attempt;
    setIsSubmitting(true);
    try {
      const tokens = await authService.googleRegister(step.registration.registrationToken, profile, attempt.signal);
      if (attempt.signal.aborted || !mounted.current) return;
      signIn({ id: tokens.customer.customerId, role: tokens.customer.role }, tokens);
    } catch (failure) {
      if (attempt.signal.aborted || !mounted.current) return;
      if (failure instanceof HttpError && ENDS_REGISTRATION.has(failure.error.code)) {
        setStep({ kind: 'failed', message: failure.message });
        return;
      }
      const fields = failure instanceof HttpError ? failure.error.fieldErrors ?? [] : [];
      const editable = fields.filter(({ field }) => EDITABLE_FIELDS.has(field));
      const other = fields.filter(({ field }) => !EDITABLE_FIELDS.has(field));
      setFieldErrors(Object.fromEntries(editable.map(({ field, message }) => [field, message])));
      if (other.length > 0) setFormError(other.map(({ message }) => message).join(' '));
      else if (editable.length === 0) setFormError(messageFor(failure));
    } finally {
      if (pending.current === attempt) {
        pending.current = null;
        setIsSubmitting(false);
      }
    }
  }

  return { step, completeProfile, isSubmitting, fieldErrors, formError };
}

function messageFor(failure: unknown) {
  if (failure instanceof HttpError) {
    return failure.status >= 500 ? 'Google sign-in is temporarily unavailable. Try again shortly.' : failure.message;
  }
  return 'Could not reach RoomScanner. Check your connection and try again.';
}
