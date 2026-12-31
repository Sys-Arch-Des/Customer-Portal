# Notification service

Booking emails and the in-app inbox of the Customer Portal (port 8007, Machine 1 database `notification_db`, M2-34).

One `booking.status.changed` event becomes stored notifications. In-app ones are pushed to open pages over STOMP
and listed by HTTP-14. The confirmation email is sent in the background.

## Endpoints

| Contract | Route | Notes |
|---|---|---|
| HTTP-14 | `GET /api/v1/notifications?cursor=&limit=` | newest first; `limit` 1 to 50, default 10; `data.nextCursor` is null on the last page |
| HTTP-14 | `PATCH /api/v1/notifications/{notificationId}/read` | returns the item; safe to repeat |
| STOMP | `/ws`, subscribe to `/user/queue/booking-updates` | see below |

- The Gateway supplies `X-User-Id` and `X-User-Role`. Without a user the answer is 401, for another role than
  `CUSTOMER` it is 403.
- An item has `notificationId`, `type` (the template code), `sourceType`, `sourceId` (the booking ID), `title`,
  `message`, `isRead` and `createdAt`. Emails are not listed.
- Other errors: 400 `VALIDATION_ERROR`, 404 `NOTIFICATION_NOT_FOUND` (also for another customer's notification),
  503 `SERVICE_UNAVAILABLE` with `Retry-After`.

## Live updates

- Native WebSocket, no SockJS. A browser cannot set headers on the handshake, so the access token goes in the
  STOMP `CONNECT` frame: `Authorization: Bearer <access JWE>`.
- Each push is one HTTP-14 item without the `data` wrapper. It is sent after the database commit.
- Clients can subscribe to `/user/queue/**` only and cannot send messages.
- The connection closes within about 10 seconds after the token expires or the customer logs out. Connect again
  with a fresh token, then read HTTP-14 for anything missed in between.
- If the revocation Redis cannot be reached, new connections are refused.

## Booking events

- Topic `rs.cp.booking.events`, type `booking.status.changed`, consumer group `rs.cp.notification` (contract §8.16).
- `CONFIRMED` stores one in-app notification and one email. `CANCELLED` stores one in-app notification and stops a
  confirmation email that has not been sent. An email the provider accepts during the cancellation stays `SENT`.
- Repeats are dropped at three levels: message ID (`inbox_message`), `(bookingId, reservationVersion)`
  (`booking_status_seen`, older versions are skipped too) and `dedup_key` (`<template code>:<booking ID>`).
- M2-40: the event may carry `returnStatus`, the customer's return payment after a cancellation. A later
  `CANCELLED` event with a higher version (PP-side or customer cancellation) and `returnStatus` `SUCCEEDED`,
  `FAILED` or `UNSUPPORTED` stores and pushes one in-app notification per booking and outcome
  (`BOOKING_RETURN_SUCCEEDED`, `BOOKING_RETURN_FAILED`, `BOOKING_RETURN_UNSUPPORTED`). `PENDING`,
  `UNKNOWN_REQUIRES_RECONCILIATION`, `NOT_REQUIRED` or no `returnStatus` add nothing beyond the cancellation, which is
  still stored once. Events without the field behave as before.
- A null `providerName` gives generic wording without a property name.
- A database error is retried until it stops, so no confirmation is lost. An unreadable or incomplete message, or one
  with a value the database refuses, is logged and skipped.

## Confirmation email

- The address is read from Identity when the email is sent (`GET /internal/v1/customers/{customerId}/contact`,
  through Eureka). It is never stored here.
- A temporary failure of Identity or the mail provider is retried after 10 seconds, 1 minute and 5 minutes. Then the
  row becomes `FAILED` with a `failure_reason`. An unknown customer or a refused request fails at once.
- A failed email never changes the booking or the in-app notification.
- Resend gets the header `Idempotency-Key: notification-<id>`, so a repeated request does not send a second email.
- To find failed emails:

```sql
SELECT notification_id, source_id, attempt_count, failure_reason
FROM notification
WHERE channel = 'EMAIL' AND status = 'FAILED';
```

## Premium emails (M2-35)

- Topic `rs.cp.membership.events`, type `membership.status.changed`, consumer group `rs.cp.notification`.
- `ACTIVE` sends `MEMBERSHIP_ACTIVATED_EMAIL` and `EXPIRED` sends `MEMBERSHIP_EXPIRED_EMAIL`. Both use the address
  lookup and retries above.

## Stay suggestions (M2-44)

- Topic `rs.cp.membership.events`, type `event.suggestions.ready`. The Membership listener handles both types, because
  two listeners of one consumer group would each get only a part of the topic.
- One in-app notification per `favoriteId`, pushed over the same STOMP queue. There is no email.
- Its HTTP-14 item also has `eventId`, `favoriteId`, `event`, `suggestedProviders` (at most two) and `searchLink`.
  Other items leave these fields out.
- Membership checks the favourite, the event and Premium before it publishes the event.
- An event that has ended by the time the message arrives is logged and skipped. Stored notifications stay readable.

## Data

No amount is shown: PP decides what is returned (D18), and the event carries the booking total only.

`V5__event_suggestions.sql` (M2-44) adds the nullable `notification.details` (jsonb) for stay suggestions. See page A6 of the
`V2__notification.sql` creates `notification_template`, `notification` and `booking_status_seen`.
`V3__membership_emails.sql` (M2-35) adds the two Premium email templates.
`V4__return_notifications.sql` (M2-40) adds the three return templates (no schema change). Their wording:

| Template | Title | Message |
| --- | --- | --- |
| `BOOKING_RETURN_SUCCEEDED` | Your return payment is complete (Figma 128:1181, 2038:21534) | The payment provider confirmed the return for your cancelled booking{{atProperty}} from {{checkIn}} to {{checkOut}}. |
| `BOOKING_RETURN_FAILED` | We couldn't complete your return payment | The return for your cancelled booking{{atProperty}} … did not go through. We're following up with the property. |
| `BOOKING_RETURN_UNSUPPORTED` | Your return payment isn't available yet | The property's return method isn't available yet for your cancelled booking{{atProperty}} …. We're following up. |

No amount is shown: PP decides what is returned (D18), and the event carries the booking total only. See page A6 of the
[data model](../../docs/data-model/README.md). Set `is_enabled` to false on a template to stop storing new
notifications of that kind.

## Settings

| Variable | Default | Use |
|---|---|---|
| `NOTIFICATION_DB_HOST`, `_PORT`, `_USER`, `_PASSWORD` | local cluster | database |
| `KAFKA_BOOTSTRAP` | `localhost:9094` | booking events |
| `JWE_KEY_BASE64` | empty | same value as Identity and the Gateway; when empty, live connections are refused |
| `REVOCATION_REDIS_HOST`, `_PORT` | `localhost`, `6379` | logout check for live connections |
| `MAIL_PROVIDER` | `smtp` | `smtp` for Mailpit, `resend` for staging and production |
| `SMTP_HOST`, `SMTP_PORT` | `localhost`, `1025` | Mailpit |
| `RESEND_API_KEY` | empty | required with `resend`; the service refuses to start without it |
| `MAIL_FROM` | `onboarding@resend.dev` | sender |
| `IDENTITY_SERVICE_URL` | `http://identity-service` | customer email |

## Limits

- The STOMP broker runs in memory. A push reaches only clients connected to the instance that handled the event.
  Running several instances needs an external broker. The inbox is complete either way.

## Tests

`mvn -B -pl notification-service -am verify` from `backend`, with Java 21 and Docker running. The tests start
PostgreSQL, Redis, Kafka and Mailpit in containers. Identity and Resend are local stubs.
