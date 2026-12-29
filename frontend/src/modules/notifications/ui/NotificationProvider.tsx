import type { ReactNode } from 'react';
import { useSession } from '../../../state/session/useSession';
import { useInbox } from '../hooks/useInbox';
import { NotificationContext } from '../hooks/useNotifications';
import { NotificationToast } from './NotificationToast';

// Keeps one inbox and one toast for every page.
export function NotificationProvider({ children }: { children: ReactNode }) {
  const { user } = useSession();
  const inbox = useInbox(user?.role === 'CUSTOMER' ? user.id : undefined);
  return (
    <NotificationContext.Provider value={inbox}>
      {children}
      <NotificationToast toast={inbox.toast} markRead={inbox.markRead} onClose={inbox.closeToast} />
    </NotificationContext.Provider>
  );
}