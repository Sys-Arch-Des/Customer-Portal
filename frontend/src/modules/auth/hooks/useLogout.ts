import { useState } from 'react';
import { sessionStore } from '../../../state/session/sessionStore';
import { useSession } from '../../../state/session/useSession';
import { authService } from '../services/authService';

type LogoutPhase = 'ready' | 'signingOut' | 'signedOut' | 'unconfirmed';

export async function performLogout(
  startServerLogout: () => Promise<void> | undefined,
  clearSession: () => void,
) {
  let request: Promise<void> | undefined;
  try {
    // The shared client reads the current Authorization header when logout starts.
    request = startServerLogout();
  } finally {
    clearSession();
  }
  await request;
}

export function useLogout() {
  const { signOut, restoreStatus } = useSession();
  const [phase, setPhase] = useState<LogoutPhase>('ready');

  async function submit() {
    if (phase !== 'ready' || restoreStatus === 'restoring') return;

    setPhase('signingOut');
    try {
      await performLogout(() => {
        const refreshToken = sessionStore.getRefreshToken();
        return refreshToken ? authService.logout(refreshToken) : undefined;
      }, signOut);
      setPhase('signedOut');
    } catch {
      setPhase('unconfirmed');
    }
  }

  return { phase, submit, isRestoring: restoreStatus === 'restoring' };
}
