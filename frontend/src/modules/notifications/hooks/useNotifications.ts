import { createContext, useContext } from 'react';
import type { InboxValue } from './useInbox';
import type { useOpenBooking } from './useOpenBooking';

export type NotificationsValue = InboxValue & ReturnType<typeof useOpenBooking>;

export const NotificationContext = createContext<NotificationsValue | null>(null);

// The shared inbox, or null outside NotificationProvider.
export const useNotifications = () => useContext(NotificationContext);