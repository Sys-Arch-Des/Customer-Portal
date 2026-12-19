import { useContext } from 'react';
import { SessionContext } from './SessionProvider';

/** Hooks reach global state through this hook, never by importing the context directly in UI code. */
export function useSession() {
  const value = useContext(SessionContext);
  if (!value) throw new Error('useSession must be used inside SessionProvider');
  return value;
}
