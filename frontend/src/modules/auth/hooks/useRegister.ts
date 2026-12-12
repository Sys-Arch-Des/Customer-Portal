import { useState } from 'react';
import { HttpError } from '../../../shared/http/httpClient';
import { authService, type RegisterInput } from '../services/authService';
import { validateRegistration } from './authValidation';

const registrationFields = new Set<string>([
  'email', 'phone', 'countryOfResidence', 'birthday', 'password', 'passportNumber',
]);

export function useRegister() {
  const [isSubmitting, setIsSubmitting] = useState(false);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [formError, setFormError] = useState('');
  const [existingAccount, setExistingAccount] = useState(false);
  const [activationEmailSent, setActivationEmailSent] = useState<boolean | null>(null);

  async function submit(input: RegisterInput, repeatPassword: string) {
    if (isSubmitting || activationEmailSent !== null) return;

    const validationErrors = validateRegistration(input, repeatPassword);
    setFieldErrors(validationErrors);
    setFormError('');
    setExistingAccount(false);
    if (Object.keys(validationErrors).length > 0) return;

    setIsSubmitting(true);

    try {
      const result = await authService.register(input);
      setActivationEmailSent(result.activationEmailSent);
    } catch (error) {
      if (error instanceof HttpError) {
        const conflictField = error.error.code === 'EMAIL_ALREADY_IN_USE' ? 'email'
          : error.error.code === 'PHONE_ALREADY_IN_USE' ? 'phone' : null;
        setExistingAccount(conflictField !== null);
        const errors = error.error.fieldErrors ?? [];
        const matchingErrors = errors.filter(({ field }) => registrationFields.has(field));
        const messages = Object.fromEntries(matchingErrors.map(({ field, message }) => [field, message]));
        if (conflictField && !messages[conflictField]) {
          messages[conflictField] = error.message;
        }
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

  return { submit, isSubmitting, fieldErrors, formError, existingAccount, activationEmailSent };
}
