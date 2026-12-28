import { useEffect, useSyncExternalStore } from 'react';
import { useSession } from '../../../state/session/useSession';
import { membershipService, type Membership } from '../services/membershipService';

//The last membership the server returned, shared by the pages and the header badge. Kept in memory only
let known: Membership | null = null;
const listeners = new Set<() => void>();

export function rememberMembership(membership: Membership) {
  known = membership;
  listeners.forEach(notify => notify());
}

function subscribe(notify: () => void) {
  listeners.add(notify);
  return () => { listeners.delete(notify); };
}

//True while the signed-in customer has Premium. The badge is decoration: a failed read only hides it
export function usePremiumBadge(enabled = true) {
  const { user } = useSession();
  const customerId = enabled ? user?.id : undefined;
  const membership = useSyncExternalStore(subscribe, () => known);

  useEffect(() => {
    if (!customerId || known?.customerId === customerId) return;
    const request = new AbortController();
    membershipService.current(request.signal)
      .then(current => { if (!request.signal.aborted && current) rememberMembership(current); })
      .catch(() => {});
    return () => request.abort();
  }, [customerId]);

  if (!customerId || membership?.customerId !== customerId || !membership.premiumUntil) return false;
  return Date.parse(membership.premiumUntil) > Date.now();
}
