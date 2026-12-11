import { useState, type FormEvent } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import { useSession } from '../../../state/session/useSession';
import { authService } from '../services/authService';
import { getErrorMessage, getFieldErrors, validateLogin, type FieldErrors } from './authValidation';

export function useLogin() {
  const navigate = useNavigate();
  const location = useLocation();
  const session = useSession();
  const initialMessage = (location.state as { message?: string } | null)?.message ?? '';
  const [identifier, setIdentifier] = useState('');
  const [password, setPassword] = useState('');
  const [fieldErrors, setFieldErrors] = useState<FieldErrors>({});
  const [message, setMessage] = useState(initialMessage);
  const [isSubmitting, setIsSubmitting] = useState(false);

  function changeIdentifier(value: string) {
    setIdentifier(value);
    setFieldErrors((current) => ({ ...current, identifier: '' }));
    setMessage('');
  }

  function changePassword(value: string) {
    setPassword(value);
    setFieldErrors((current) => ({ ...current, password: '' }));
    setMessage('');
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const errors = validateLogin({ identifier, password });
    setFieldErrors(errors);
    if (Object.keys(errors).length) return;

    setIsSubmitting(true);
    setMessage('');
    try {
      const authSession = await authService.login({ identifier: identifier.trim(), password });
      session.signIn(authSession.user, authSession.accessToken, authSession.refreshToken);
      navigate('/');
    } catch (error) {
      setFieldErrors(getFieldErrors(error));
      setMessage(getErrorMessage(error));
    } finally {
      setIsSubmitting(false);
    }
  }

  return {
    identifier, changeIdentifier, password, changePassword, fieldErrors, message, isSubmitting, submit,
  };
}
