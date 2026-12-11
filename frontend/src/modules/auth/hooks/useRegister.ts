import { useState, type FormEvent } from 'react';
import { useNavigate } from 'react-router-dom';
import { authService, type RegisterRequest } from '../services/authService';
import { getErrorMessage, getFieldErrors, validateRegister, type FieldErrors } from './authValidation';

const EMPTY_VALUES: RegisterRequest = {
  displayName: '', email: '', phone: '', password: '', countryCode: '',
};

export function useRegister() {
  const navigate = useNavigate();
  const [values, setValues] = useState(EMPTY_VALUES);
  const [fieldErrors, setFieldErrors] = useState<FieldErrors>({});
  const [message, setMessage] = useState('');
  const [isSubmitting, setIsSubmitting] = useState(false);

  function change(field: keyof RegisterRequest, value: string) {
    setValues((current) => ({ ...current, [field]: value }));
    setFieldErrors((current) => ({ ...current, [field]: '' }));
    setMessage('');
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const errors = validateRegister(values);
    setFieldErrors(errors);
    setMessage('');
    if (Object.keys(errors).length) return;

    setIsSubmitting(true);
    try {
      await authService.register({ ...values, displayName: values.displayName.trim(), email: values.email.trim(), phone: values.phone.trim() });
      navigate('/activate', { state: { email: values.email.trim() } });
    } catch (error) {
      setFieldErrors(getFieldErrors(error));
      setMessage(getErrorMessage(error));
    } finally {
      setIsSubmitting(false);
    }
  }

  return { values, fieldErrors, message, isSubmitting, change, submit };
}
