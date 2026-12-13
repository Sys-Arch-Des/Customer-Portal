import { useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { useSession } from '../../../state/session/useSession';
import { authService, type LoginInput } from '../services/authService';
import { normalizePhone, validateLogin } from './authValidation';

export function useLogin() {
  const { signIn } = useSession();
  const [isSubmitting, setIsSubmitting] = useState(false);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [error, setError] = useState('');
  const [errorCode, setErrorCode] = useState('');

  function clearError() {
    setError('');
    setErrorCode('');
  }

  async function submit(input: LoginInput) {
    if (isSubmitting) return;

    const credentials = input.identifier.startsWith('+')
      ? { ...input, identifier: normalizePhone(input.identifier) }
      : input;
    const validationErrors = validateLogin(credentials);
    setFieldErrors(validationErrors);
    clearError();
    if (Object.keys(validationErrors).length > 0) return;

    setIsSubmitting(true);
    try {
      const tokens = await authService.login(credentials);
      const { customerId, role } = tokens.customer;
      signIn({ id: customerId, role }, tokens);
    } catch (failure) {
      if (failure instanceof HttpError) {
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
      setIsSubmitting(false);
    }
  }

  return { submit, isSubmitting, fieldErrors, error, errorCode, clearError };
}
