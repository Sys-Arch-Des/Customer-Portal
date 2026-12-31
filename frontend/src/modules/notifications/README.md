# notifications module

Header bell, notification centre and live toast (CP-UI-08, CP-UI-14, CP-MONEY-M02).

| Part | Source | Behaviour |
| --- | --- | --- |
| Bell | HTTP-14 | Unread count, `9+` above nine. HTTP-14 has no total, so older pages are read until ten are unread or the inbox ends. Hidden for guests and admins. |
| `/notifications` | HTTP-14 | Newest first, 20 per page. **Mark as read** and **View booking**. |
| Toast | STOMP `/user/queue/booking-updates` | Closes after 8 seconds. The notification stays in the inbox. |

- `NotificationProvider` keeps one inbox and one connection for every page. Signing out drops both.
- Every connect reads from the newest page down to the first known notification, so nothing missed offline is left out. It goes on to the oldest unread one, because another tab or device may have read it. No toast is shown for these.
- `sourceId` is the PP booking ID. **View booking** finds the CP order ID in HTTP-20, or opens `/bookings`.
- A stay suggestion (`sourceType` EVENT, CP-EVENT-M03) also has `event`, `suggestedProviders` and `searchLink`. It uses the same queue and toast.
- The booking pages keep their own connection to refresh the view. Both use `shared/realtime/bookingQueue.ts`.

```
ui/        React components (.tsx): rendering and user interaction only
hooks/     use* hooks: state, validation, calls into the service
services/  API calls through shared/http/httpClient only
```

UI must not call `fetch` or the HTTP helper directly (FE-L02).
