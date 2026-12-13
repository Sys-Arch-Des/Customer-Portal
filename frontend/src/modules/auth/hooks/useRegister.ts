import { useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { authService, type RegisterInput } from '../services/authService';
import { normalizePhone, validateRegistration } from './authValidation';

const registrationFields = new Set<string>([
  'email', 'phone', 'countryOfResidence', 'birthday', 'password', 'passportNumber',
]);

export function useRegister() {
  const [isSubmitting, setIsSubmitting] = useState(false);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [formError, setFormError] = useState('');
  const [conflictField, setConflictField] = useState<'email' | 'phone' | null>(null);
  const [registration, setRegistration] = useState<Awaited<ReturnType<typeof authService.register>> | null>(null);

  function editContactDetails() {
    setConflictField(null);
    setFieldErrors({});
    setFormError('');
  }

  async function submit(input: RegisterInput, repeatPassword: string) {
    if (isSubmitting || registration) return;

    const details = { ...input, phone: normalizePhone(input.phone) };
    const validationErrors = validateRegistration(details, repeatPassword);
    setFieldErrors(validationErrors);
    setFormError('');
    setConflictField(null);
    if (Object.keys(validationErrors).length > 0) return;

    setIsSubmitting(true);

    try {
      setRegistration(await authService.register(details));
    } catch (error) {
      if (error instanceof HttpError) {
        const conflictField = error.error.code === 'EMAIL_ALREADY_IN_USE' ? 'email'
          : error.error.code === 'PHONE_ALREADY_IN_USE' ? 'phone' : null;
        setConflictField(conflictField);
        if (conflictField) return;
        const errors = error.error.fieldErrors ?? [];
        const matchingErrors = errors.filter(({ field }) => registrationFields.has(field));
        const messages = Object.fromEntries(matchingErrors.map(({ field, message }) => [field, message]));
        setFieldErrors(messages);

        if (Object.keys(messages).length === 0 || matchingErrors.length !== errors.length) {
          setFormError(error.message);
        }
      } else {
        setFormError('Could not submit registration. Please try again.');
      }
    } finally {
      setIsSubmitting(false);
    }
  }

  return { submit, isSubmitting, fieldErrors, formError, conflictField, editContactDetails, registration };
}
