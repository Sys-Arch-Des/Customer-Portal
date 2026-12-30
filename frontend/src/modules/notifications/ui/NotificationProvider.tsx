import type { ReactNode } from 'react';
import { useSession } from '../../../state/session/useSession';
import { useInbox } from '../hooks/useInbox';
import { NotificationContext } from '../hooks/useNotifications';
import { useOpenBooking } from '../hooks/useOpenBooking';
import { NotificationToast } from './NotificationToast';

// Keeps one inbox, one toast and one booking opener for every page.
export function NotificationProvider({ children }: { children: ReactNode }) {
  const { user } = useSession();
  const customerId = user?.role === 'CUSTOMER' ? user.id : undefined;
  const inbox = useInbox(customerId);
  const { opening, open } = useOpenBooking(customerId, inbox.markRead);
  return (
    <NotificationContext.Provider value={{ ...inbox, opening, open }}>
      {children}
      <NotificationToast toast={inbox.toast} opening={opening} open={open} onClose={inbox.closeToast} />
    </NotificationContext.Provider>
  );
}