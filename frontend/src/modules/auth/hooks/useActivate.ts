import { useEffect, useState } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import { HttpError } from '../../../shared/http/httpClient';
import { authService } from '../services/authService';

export function useActivate() {
  const location = useLocation();
  const navigate = useNavigate();
  const [code, setCode] = useState('');
  const [isActivating, setIsActivating] = useState(false);
  const [isActive, setIsActive] = useState(false);
  const [error, setError] = useState('');
  const [linkUnavailable, setLinkUnavailable] = useState(false);

  useEffect(() => {
    const fragment = new URLSearchParams(location.hash.slice(1));
    const query = new URLSearchParams(location.search);
    const token = fragment.get('activationToken') ?? query.get('activationToken');
    if (token === null) return;
    setCode(token);
    navigate(location.pathname, { replace: true });
  }, [location.hash, location.pathname, location.search, navigate]);

  async function submit() {
    if (isActivating || isActive) return;
    const token = code.trim();
    setLinkUnavailable(false);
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
      if (failure instanceof HttpError && failure.error.code === 'ACTIVATION_TOKEN_EXPIRED') {
        setLinkUnavailable(true);
        setError('This activation code has expired.');
      } else if (failure instanceof HttpError && failure.error.code === 'ACTIVATION_TOKEN_ALREADY_USED') {
        setLinkUnavailable(true);
        setError('This activation code has already been used. You can try signing in.');
      } else {
        setError('Could not activate your account. Check the code and try again.');
      }
    } finally {
      setIsActivating(false);
    }
  }

  return { code, setCode, isActivating, isActive, error, linkUnavailable, submit };
}
