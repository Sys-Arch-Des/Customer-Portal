# Payment core (M2-19)

Payment owns the PayPal merchant integration. It opens pay-now checkouts for Booking, captures approved PayPal
orders server-side, verifies webhooks and tells Booking about the one winning payment of each order. PayPal is the
only gateway (D4, 19 Dec). Escrow is designed in [ESCROW.md](ESCROW.md) and is not implemented here.

| Route | Contract | Caller | Behaviour |
| --- | --- | --- | --- |
| GET `/api/v1/payments/providers` | HTTP-28 | SPA (customer) | BOOKING: `quoteId` (required) priced from Booking's stored quote. MEMBERSHIP: `currency`. Optional `country`. `unavailableReason` when empty. |
| GET `/api/v1/payments/{paymentId}` | HTTP-29 | SPA (customer) | The customer's own attempt; another customer's ID is `404`. |
| POST `/internal/v1/booking-payments` | booking-service README | Booking via Eureka | First pay-now attempt of an order. Not routed by the Gateway. |
| GET `/api/v1/payment-callbacks/paypal/return` | §5 callbacks | Browser from PayPal | Captures, then `303` to `<FRONTEND_BASE_URL>/payments/<paymentId>`. |
| GET `/api/v1/payment-callbacks/paypal/cancel` | §5 callbacks | Browser from PayPal | Closes an uncaptured attempt as `FAILED` / `PAYER_CANCELLED`, then the same `303`. |
| POST `/api/v1/payment-callbacks/paypal/webhook` | §5 callbacks | PayPal | Verified with PayPal, deduplicated by event ID, then settled by a PayPal query. |

The `payment-callbacks` routes are public on the Gateway (no customer token). The SPA page at `/payments/:paymentId`
belongs to M2-42; it reads HTTP-29 and shows `failureMessage`.

## Adapter registry (HTTP-28)

`cp.payment.providers.<code>` lists purposes, currencies, countries, capabilities and minimum totals. A
combination is offered only when the entry is enabled and its adapter has credentials, so HTTP-28 never lists what
checkout would refuse. The PayPal entry offers `BOOKING` and `MEMBERSHIP` in USD for VN and TH, with capability
`PAY_NOW` only: `AUTHORIZE`, `CAPTURE`, `REFUND` and `PAYOUT` are added together with the code that runs them.
For BOOKING, HTTP-28 takes `quoteId` and reads that quote's total, currency and hold from Booking
(`GET /internal/v1/booking-quotes/{quoteId}?customerId=`, Eureka `booking-service`, 2 s timeout), never from the
browser. Unknown or foreign quote: `404 QUOTE_NOT_FOUND`; not held: `409 QUOTE_EXPIRED`; Booking unavailable:
`503 BOOKING_TEMPORARILY_UNAVAILABLE`. MEMBERSHIP is priced from `cp.payment.premium-price` (USD 100.00,
CP-SUB-S01), with `currency` only as a filter. An empty list carries `unavailableReason`, checked in this order:
`COUNTRY_NOT_SUPPORTED`, `CURRENCY_NOT_SUPPORTED`, `AMOUNT_BELOW_MINIMUM` (below USD 1.00, D23). The UI then offers HTTP-31 to release the hold; checkout itself still
refuses with `422 AMOUNT_BELOW_MINIMUM`.

## Booking checkout

Request and reply are the shapes in the booking-service README. The reply is not wrapped in `data`.

1. Validate the body, select the adapter (`422 PAYMENT_PROVIDER_NOT_SUPPORTED`, `CURRENCY_NOT_SUPPORTED`,
   `AMOUNT_BELOW_MINIMUM`; `503 PAYMENT_PROVIDER_UNAVAILABLE` without credentials) and refuse a `payBy` in the
   past (`409 QUOTE_EXPIRED`).
2. Claim `(customerId, attemptKey)` with the SHA-256 of the canonical request. The same key and body return the
   same attempt; another body is `409 IDEMPOTENCY_CONFLICT`. An order with another open attempt is
   `409 PAYMENT_ATTEMPT_IN_PROGRESS`, a paid order `409 PAYMENT_ALREADY_SUCCEEDED`.
3. Create the PayPal order (`intent=CAPTURE`, `PayPal-Request-Id: cp-<paymentId>-create`, return and cancel URLs
   under `PAYMENT_CALLBACK_BASE_URL`). No answer from PayPal: `503 PAYMENT_PROVIDER_UNAVAILABLE` with
   `Retry-After: 10`. The attempt stays `CREATED`, and Booking's retry with the same key reuses PayPal's first
   order. A PayPal refusal: `FAILED` and `422 PAYMENT_PROVIDER_REJECTED`, replayed for that key.
4. `201` with `cpPaymentId`, `paymentStatus: PAYER_ACTION_REQUIRED`, the PayPal `checkoutUrl` and
   `expiresAt` (= `payBy`).

## Settlement

The return link, the cancel link and verified webhooks all go through `SettlementService`:

| PayPal answer | Status | Notes |
| --- | --- | --- |
| Capture `COMPLETED`, same amount and currency | `SUCCEEDED` | First success of the order is the winner; outbox event below. |
| Capture `PENDING` | `PAYMENT_PENDING` | Settled later by a verified `PAYMENT.CAPTURE.*` webhook and a capture query. |
| Capture `DECLINED`/`FAILED`, or 422 such as `INSTRUMENT_DECLINED` | `FAILED` | `failureCode` keeps PayPal's issue name; `failureMessage` is CP's text. |
| 422 `ORDER_NOT_APPROVED` or `PAYER_ACTION_REQUIRED` | stays `PAYER_ACTION_REQUIRED` | Nothing was charged. |
| Timeout, connection error, 5xx, 429, our 401/403 | `UNKNOWN_REQUIRES_RECONCILIATION` | Never success or failure. A later trigger retries the same capture request ID. |
| `COMPLETED` with another amount | `UNKNOWN_REQUIRES_RECONCILIATION` | `AMOUNT_MISMATCH`; never handed to Booking. |

- CP sends a capture POST only while at least `cp.payment.capture-margin` (2 s) of the hold is left. The adapter
  checks this deadline again after any OAuth token refresh, right before the POST. If it passed during the refresh,
  a first capture is not sent and the attempt expires (`CHECKOUT_EXPIRED`, nothing was charged); a retry of an
  earlier unconfirmed capture only reads the order.
- Only one worker sends a capture for an attempt: the capture step first takes a per-attempt lease
  (`capture_lease_id`, `capture_lease_until`, 30 s, database clock). Another trigger meanwhile does nothing and
  reports "not settled yet" (a webhook answers `503`). A first capture that missed its deadline expires the attempt
  only while its worker still holds the lease, so an expiry can never hide a capture another worker sent. A lease
  left by a crashed worker lapses and the next trigger retries with the same `PayPal-Request-Id`.
- CP sends a capture POST only before `payBy`. After it, an attempt whose capture was requested but not confirmed
  (an unknown answer, or a crash after the request was marked) is only read with `GET /v2/checkout/orders/{id}`: a
  capture PayPal already took is verified as usual, and an order without one stays
  `UNKNOWN_REQUIRES_RECONCILIATION` / `HOLD_ENDED_BEFORE_CAPTURE` for M2-31, because an earlier POST may still land.
- Claiming a new attempt and recording a winner take the same per-order advisory lock
  (`pg_advisory_xact_lock(hashtext('cp-payment-order:<purpose>:<id>'))`), so a paid order never gets a second
  checkout. A verified `PAYMENT.CAPTURE.COMPLETED`/`DENIED`/`DECLINED` webhook stays unprocessed (`503`) while
  PayPal's capture query still shows the capture pending.
- CP captures only before `payBy`. An approval after the hold ended closes the attempt as `EXPIRED` /
  `CHECKOUT_EXPIRED` without a capture, so no money moves. A sweep (every 30 s) does the same for attempts nobody
  approved. Attempts with a capture request are never expired by the clock.
- A cancelled attempt is never captured, also when the old PayPal tab is approved later.
- Webhooks: PayPal's `verify-webhook-signature` must answer `SUCCESS` (`400 WEBHOOK_SIGNATURE_INVALID`
  otherwise, `503` when PayPal cannot be asked or `PAYPAL_WEBHOOK_ID` is unset). The event ID is stored in
  `payment_gateway_event` and processed once. If PayPal does not confirm the outcome yet, the webhook answers `503`
  so PayPal redelivers it.

### Winner event for Booking (M2-30) and Membership (M2-35)

In the transaction that records the winner, Payment writes `payment.attempt.succeeded` to topic
`rs.cp.payment.events` through the cp-messaging outbox, keyed by the order ID:

```json
{ "paymentId": "…", "purpose": "BOOKING", "purposeRefId": "<orderId>", "customerId": "…",
  "paymentProvider": "PAYPAL", "paymentStatus": "SUCCEEDED", "amount": { "amount": 4500, "currency": "USD" },
  "gatewayAmount": { "amount": 4500, "currency": "USD" }, "captureReference": "<PayPal capture ID>",
  "merchantReference": "<orderId>", "paidAt": "2026-12-19T05:00:00Z" }
```

The topic is CP-internal and is not on Machine 4 yet (auto-creation is off there); provision it with a CP-only ACL
together with the Booking consumer in M2-30. A second verified success for an order is recorded with
`LATE_SUCCESS_REQUIRES_COMPENSATION` and never becomes the winner (compensation is M2-31).

### Refund after a definitive PP rejection (M2-30)

`POST /internal/v1/booking-payments/{paymentId}/refunds` (Booking only, no Gateway route):

```json
{ "operationId": "refund-<orderId>-v1", "orderId": "…", "amount": { "amount": 4500, "currency": "USD" },
  "reasonCode": "BOOKING_REJECTED" }
```

- Only the order's winning attempt is refundable, only in full (`422 REFUND_AMOUNT_MISMATCH`), and only under one
  `operationId` per payment (`409 IDEMPOTENCY_CONFLICT`). Another order's payment answers `404`.
- The `payment_refund` row is committed before PayPal is called. PayPal gets `PayPal-Request-Id: cp-<operationId>`,
  so a retry after a timeout or crash returns PayPal's first refund (`POST /v2/payments/captures/{id}/refund`).
- Reply `200` with `status`: `PENDING` (no definitive answer yet; Booking asks again with the same operationId),
  `SUCCEEDED` (`refundReference` is PayPal's refund ID) or `FAILED` (`failureCode` is PayPal's issue). The attempt
  moves `SUCCEEDED → REFUND_PENDING → REFUNDED | REFUND_FAILED`. A refund already made in the PayPal dashboard
  (`CAPTURE_FULLY_REFUNDED`) counts as `SUCCEEDED`.

## Physical data model (`payment_db`, Flyway V2, V3)

| Table | Purpose |
| --- | --- |
| `payment_transaction` | One row per attempt: caller key and hash, amount, `pay_by`, PayPal order and capture, status, exact failure, winner |
| `payment_gateway_event` | Verified PayPal webhook deliveries by event ID, with the attempt they settled |
| `payment_refund` | V3: the one refund of a booking's winning capture, keyed by Booking's `operationId` |

Constraints: `UNIQUE (customer_id, idempotency_key)`, PayPal order and capture IDs unique per gateway, one winner per
order (partial unique index) and one open attempt per order (partial unique index on the open statuses).

Differences from the ERD page "CP · Payments · Planned", to be applied with the ERD update:

- `gateway` CHECK is `PAYPAL` only, and the page title and notes still mention VNPAY.
- `status` CHECK includes `CAPTURED_HELD` (contract §1.4, R7).
- New columns `pay_by`, `checkout_url`, `capture_requested_at`, `psp_capture_reference`, `gateway_amount_minor`,
  `gateway_currency` and `winner` on `payment_transaction`. The ERD keeps the capture fields on
  `payment_operation`, which M2-19 does not create (refunds and payouts arrive with M2-30 and M2-40).
- `escrow_state` and `settlement_mode` are not created yet (escrow, M2-49).
- New table `payment_gateway_event` replaces `payment_operation.gateway_event_id` for webhook deduplication.

## Configuration

| Property | Environment | Notes |
| --- | --- | --- |
| `cp.payment.paypal.client-id` / `client-secret` | `PAYPAL_CLIENT_ID` / `PAYPAL_CLIENT_SECRET` | Sandbox REST app. Empty: no provider is offered. Never logged. |
| `cp.payment.paypal.webhook-id` | `PAYPAL_WEBHOOK_ID` | Webhook for `<callback base>/api/v1/payment-callbacks/paypal/webhook` |
| `cp.payment.paypal.base-url` | `PAYPAL_BASE_URL` | `https://api-m.sandbox.paypal.com` |
| `cp.payment.paypal.read-timeout` | | `3s`, because Booking waits 5 s for the checkout |
| `cp.payment.callback-base-url` | `PAYMENT_CALLBACK_BASE_URL` | Defaults to `FRONTEND_BASE_URL`, whose nginx or Vite proxy forwards `/api` |
| `cp.payment.frontend-base-url` | `FRONTEND_BASE_URL` | Target of the return redirect |
| `cp.payment.booking.base-url` | `BOOKING_SERVICE_URL` | `http://booking-service` through Eureka (HTTP-28 quote read) |
| `cp.payment.premium-price` | | `amount: 10000`, `currency: USD`. Must match the price Membership charges (M2-35) |
| `cp.payment.capture-margin` | | `2s`: no capture POST is sent closer than this to `payBy` |
| `cp.payment.capture-lease` | | `30s`: how long one worker owns the right to send a capture |
| `spring.kafka.consumer.group-id` | | `rs.cp.payment` (Machine 4 grants CP groups by prefix) |

Register the webhook in the PayPal app for at least `CHECKOUT.ORDER.APPROVED`, `PAYMENT.CAPTURE.COMPLETED`,
`PAYMENT.CAPTURE.PENDING`, `PAYMENT.CAPTURE.DENIED` and `PAYMENT.CAPTURE.DECLINED`. PayPal needs a public HTTPS URL,
for example `https://staging.roomscanner.site/api/v1/payment-callbacks/paypal/webhook` once Payment is deployed
there. Without a webhook the return link still captures; webhooks settle pending and unknown captures.

## Verification

Run `mvn -B -pl payment-service -am verify` from `backend` with JDK 21 and Docker. `PaymentFlowTests` starts
PostgreSQL with `infra/postgres/init-shared.sh` and a local server that plays PayPal (OAuth, Orders v2, Payments v2
and webhook verification, honouring `PayPal-Request-Id`).
