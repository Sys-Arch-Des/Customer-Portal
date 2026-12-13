import { useEffect, useState } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import { HttpError } from '../../../shared/http/httpClient';
import { authService } from '../services/authService';
import { readActivationLink } from './activationLink';

export function useActivate() {
  const location = useLocation();
  const navigate = useNavigate();
  const [code, setCode] = useState('');
  const [isActivating, setIsActivating] = useState(false);
  const [isActive, setIsActive] = useState(false);
  const [error, setError] = useState('');
  const [recovery, setRecovery] = useState<'link' | 'account' | null>(null);

  useEffect(() => {
    const token = readActivationLink(location.search, location.hash);
    if (token === null) return;
    setCode(token);
    setRecovery(null);
    setError('');
    navigate(location.pathname, { replace: true });
  }, [location.hash, location.pathname, location.search, navigate]);

  async function submit() {
    if (isActivating || isActive || recovery) return;
    const token = code.trim();
    if (!token) {
      setError('Enter the activation code from your email.');
      return;
    }
    setIsActivating(true);
    setError('');

    try {
      await authService.activate(token);
      setCode('');
      setIsActive(true);
    } catch (failure) {
      const reason = failure instanceof HttpError ? failure.error.code : undefined;
      if (reason === 'ACCOUNT_NOT_PENDING_ACTIVATION') {
        setCode('');
        setRecovery('account');
      } else if (reason === 'ACTIVATION_TOKEN_EXPIRED') {
        setRecovery('link');
        setError('This activation code has expired.');
      } else if (reason === 'ACTIVATION_TOKEN_ALREADY_USED') {
        setRecovery('link');
        setError('This activation code has already been used.');
      } else if (reason === 'ACTIVATION_TOKEN_INVALID') {
        setRecovery('link');
        setError('This activation code is invalid.');
      } else {
        setError('Could not activate your account. Check the code and try again.');
      }
    } finally {
      setIsActivating(false);
    }
  }

  function useDifferentCode() {
    setCode('');
    setError('');
    setRecovery(null);
  }

  return { code, setCode, isActivating, isActive, error, recovery, submit, useDifferentCode };
}
