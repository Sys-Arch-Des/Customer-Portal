import { useState, type FormEvent } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import { authService } from '../services/authService';
import { getErrorMessage, getFieldErrors, validateActivation, type FieldErrors } from './authValidation';

export function useActivate() {
  const navigate = useNavigate();
  const location = useLocation();
  const initialEmail = (location.state as { email?: string } | null)?.email ?? '';
  const [email, setEmail] = useState(initialEmail);
  const [code, setCode] = useState('');
  const [fieldErrors, setFieldErrors] = useState<FieldErrors>({});
  const [message, setMessage] = useState('');
  const [isSubmitting, setIsSubmitting] = useState(false);

  function changeEmail(value: string) {
    setEmail(value);
    setFieldErrors((current) => ({ ...current, email: '' }));
    setMessage('');
  }

  function changeCode(value: string) {
    setCode(value);
    setFieldErrors((current) => ({ ...current, code: '' }));
    setMessage('');
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const errors = validateActivation(email, code);
    setFieldErrors(errors);
    setMessage('');
    if (Object.keys(errors).length) return;

    setIsSubmitting(true);
    try {
      const result = await authService.activate({ email: email.trim(), code: code.trim() });
      if (!result.activated) {
        setMessage(result.message || 'We could not verify that activation code. Check it and try again.');
        return;
      }
      navigate('/login', { state: { message: 'Your account is active. You can now sign in.' } });
    } catch (error) {
      setFieldErrors(getFieldErrors(error));
      setMessage(getErrorMessage(error));
    } finally {
      setIsSubmitting(false);
    }
  }

  return {
    email, changeEmail, code, changeCode, fieldErrors, message, isSubmitting, submit,
  };
}
