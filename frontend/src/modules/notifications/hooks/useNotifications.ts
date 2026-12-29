import { createContext, useContext } from 'react';
import type { InboxValue } from './useInbox';

export const NotificationContext = createContext<InboxValue | null>(null);

// The shared inbox, or null outside NotificationProvider.
export const useNotifications = () => useContext(NotificationContext);