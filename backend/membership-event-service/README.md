# Membership and event service

Premium membership (M2-35), regional events (M2-36) and stay suggestions (M2-44) of the Customer Portal. Port 8004, database `membership_db`.

## Endpoints

| Contract | Route | Notes |
|---|---|---|
| HTTP-09 | `GET /api/v1/memberships/me` | The caller's membership, calculated at request time. A Standard customer has no dates or amount. |
| HTTP-10 | `POST /api/v1/memberships/purchases` | Body `{"paymentProvider":"PAYPAL"}`. `202` with `checkoutUrl`. The price is never read from the client. |
| HTTP-11 | `GET /api/v1/events`, `GET /api/v1/events/{eventId}` | Active Premium only. The list has ongoing and upcoming events. |
| HTTP-12 | `GET`, `POST /api/v1/admin/events`, `PATCH`, `DELETE /api/v1/admin/events/{eventId}` | Admins only. The list also has past events and the number of favourites. |
| HTTP-12 | `GET /api/v1/admin/events/cities` | The cities of the event form. |
| HTTP-13 | `POST`, `DELETE /api/v1/events/{eventId}/favourite` | Active Premium only. `202` with the `favoriteId`, `204` after removal. |
| CP-04 | `rs.cp.customer.request` / `.response` | `membership.get.request` from PP. `CUSTOMER_NOT_FOUND` for an ID that Identity never announced. |
| PP-07a | `rs.cp.event.favorite.request` / `.response` | `event.suggestions.request` to PP when a favourite is due. See Stay suggestions. |

HTTP-10 errors: `409 PREMIUM_ALREADY_ACTIVE`, `PAYMENT_ALREADY_SUCCEEDED`, `PAYMENT_ATTEMPT_IN_PROGRESS`;
`422 PREMIUM_NOT_ON_SALE` and Payment's refusals; `503 PAYMENT_TEMPORARILY_UNAVAILABLE` with `Retry-After`.

HTTP-11 to HTTP-13 errors: `403 PREMIUM_REQUIRED` for a Standard or expired customer, `403 FORBIDDEN` for the wrong role,
`404 EVENT_NOT_FOUND`, `409 EVENT_ENDED`, and `400 VALIDATION_ERROR` with every invalid field in `fieldErrors`.

## Purchase

1. A customer has at most one open purchase. Asking again returns the PayPal checkout that is still open.
2. Payment opens the checkout over `rs.cp.payment.checkout.request` / `.response` (BE-U02). The attempt key is
   `membership-<purchaseId>-<attemptNo>`. A failed, cancelled or expired attempt is followed by a new one.
3. Only `payment.attempt.succeeded` with purpose `MEMBERSHIP` on `rs.cp.payment.events` activates Premium. A failed
   payment grants nothing.
4. Premium lasts 12 months and does not renew.

## Expiry

- Access ends at `period_end`, because every read compares the period with the current time.
- A job marks ended periods `EXPIRED` every minute and publishes the event for the email.

## Regional events and favourites

- `event_city` lists the cities an event can be in. The codes are PP's `service_city` codes. The country and the time
  zone of an event come from its city. `viet-tri` is not on PP's list yet.
- An event has local dates, and both days are included. `startsAt` and `endsAt` are calculated from them.
- Deleting an event sets it to `CANCELLED` and removes its favourites in the same transaction.
- A customer has at most one active favourite per event, also when requests race. Saving again after a removal creates a
  new `favoriteId`.
- `notify_on` is when CP asks PP for stay suggestions: 60 days before the start, or at once when that day has passed.
  This gives the dates of the CP-EVENT-U03 example. It is set when the favourite is saved, so a later edit of the event
  does not move it.

## Stay suggestions (PP-07a)

1. A job finds due favourites every 2 seconds and sends `event.suggestions.request` through the outbox. The request has
   the opaque `favoriteId` and the event, never the customer.
2. Without a reply it is sent again three times, five seconds apart, and then every 15 minutes until PP answers or the
   event ends. Every resend keeps its `correlationId`. `suggestion_request` stores it, so a restart loses nothing.
3. `SuggestionReplyListener` has its own consumer group, `rs.cp.membership.event-suggestions`.
4. Before the customer hears about it, the reply is checked again:

| Situation | Result |
|---|---|
| Favourite removed, also when it was saved again | Skipped |
| Event ended or deleted | Skipped |
| Event edited after the request | Skipped, PP is asked again with the new details |
| Premium ended | Skipped, PP is asked again if the customer buys Premium again |
| Retryable error from PP | The request stays open and is sent again |
| Final error from PP | The request and the favourite become `FAILED` |

Removing the favourite, deleting or editing the event, or losing Premium also drops the sends that still wait in the
outbox, for example while Kafka is down. A final error from PP follows the same checks as a reply.

A valid reply becomes `event.suggestions.ready` with at most two providers. PP may return none; the customer then still
gets the event and the search link.

## Kafka events

| Topic | Type | Direction |
|---|---|---|
| `rs.cp.membership.events` | `membership.status.changed` | Published through the outbox, `ACTIVE` or `EXPIRED`. Notification sends the email. |
| `rs.cp.membership.events` | `event.suggestions.ready` | Published through the outbox. Notification shows it in the app. |
| `rs.cp.payment.events` | `payment.attempt.succeeded` | Consumed through the inbox |
| `rs.cp.identity.events` | `customer.activated` | Consumed through the inbox. One `membership_customer` row per customer. |

## Settings

| Property | Default | Use |
|---|---|---|
| `cp.membership.checkout-window` | `30m` | How long one PayPal checkout can be paid |
| `cp.membership.checkout-timeout` | `12s` | How long HTTP-10 waits for Payment |
| `cp.membership.expiry-sweep` | `1m` | Pause between expiry runs |
| `cp.membership.suggestion-sweep` | `2s` | Pause between runs that send PP-07a requests |
| `cp.membership.suggestion-retry` | `15m` | Pause between sends after four unanswered ones |

The consumer group is `rs.cp.membership`; Machine 4 grants CP groups by the `rs.cp.` prefix.

## Tests

`mvn -B -pl membership-event-service -am verify` from `backend`, with Java 21 and Docker running.