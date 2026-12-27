# Membership and event service

Premium membership of the Customer Portal (port 8004, database `membership_db`, M2-35). Regional events are M2-36.

## Endpoints

| Contract | Route | Notes |
|---|---|---|
| HTTP-09 | `GET /api/v1/memberships/me` | The caller's membership, calculated at request time. A Standard customer has no dates or amount. |
| HTTP-10 | `POST /api/v1/memberships/purchases` | Body `{"paymentProvider":"PAYPAL"}`. `202` with `checkoutUrl`. The price is never read from the client. |
| CP-04 | `rs.cp.customer.request` / `.response` | `membership.get.request` from PP. `CUSTOMER_NOT_FOUND` for an ID that Identity never announced. |

HTTP-10 errors: `409 PREMIUM_ALREADY_ACTIVE`, `PAYMENT_ALREADY_SUCCEEDED`, `PAYMENT_ATTEMPT_IN_PROGRESS`;
`422 PREMIUM_NOT_ON_SALE` and Payment's refusals; `503 PAYMENT_TEMPORARILY_UNAVAILABLE` with `Retry-After`.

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

## Events

| Topic | Type | Direction |
|---|---|---|
| `rs.cp.membership.events` | `membership.status.changed` | Published through the outbox, `ACTIVE` or `EXPIRED`. Notification sends the email. |
| `rs.cp.payment.events` | `payment.attempt.succeeded` | Consumed through the inbox |
| `rs.cp.identity.events` | `customer.activated` | Consumed through the inbox. One `membership_customer` row per customer. |

## Settings

| Property | Default | Use |
|---|---|---|
| `cp.membership.checkout-window` | `30m` | How long one PayPal checkout can be paid |
| `cp.membership.checkout-timeout` | `12s` | How long HTTP-10 waits for Payment |
| `cp.membership.expiry-sweep` | `1m` | Pause between expiry runs |

The consumer group is `rs.cp.membership`; Machine 4 grants CP groups by the `rs.cp.` prefix.

## Tests

`mvn -B -pl membership-event-service -am verify` from `backend`, with Java 21 and Docker running.