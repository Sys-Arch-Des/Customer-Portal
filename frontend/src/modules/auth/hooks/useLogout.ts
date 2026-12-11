import { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useSession } from '../../../state/session/useSession';

export function useLogout() {
  const navigate = useNavigate();
  const session = useSession();
  const [message, setMessage] = useState('');
  const [isSubmitting, setIsSubmitting] = useState(false);

  async function logout() {
    setMessage('');
    setIsSubmitting(true);
    try {
      await session.signOut();
      navigate('/login', { state: { message: 'You have been signed out.' } });
    } catch {
      setMessage('Your device signed out, but the server could not be reached to revoke the session.');
    } finally {
      setIsSubmitting(false);
    }
  }

  return { message, isSubmitting, logout };
}
