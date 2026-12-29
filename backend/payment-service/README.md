# Payment core (M2-19, M2-30, M2-31, M2-71)

Payment owns the PayPal merchant integration. It opens pay-now checkouts for Booking, captures approved PayPal
orders server-side, verifies webhooks and tells Booking about the one winning payment of each order. PayPal is the
only gateway (D4, 19 Dec). Escrow is designed in [ESCROW.md](ESCROW.md) and is not implemented here.

| Route | Contract | Caller | Behaviour |
| --- | --- | --- | --- |
| GET `/api/v1/payments/providers` | HTTP-28 | SPA (customer) | BOOKING: `quoteId` (required) priced from Booking's stored quote. MEMBERSHIP: `currency`. Optional `country`. `unavailableReason` when empty. |
| GET `/api/v1/payments/{paymentId}` | HTTP-29 | SPA (customer) | The customer's own attempt; another customer's ID is `404`. `fxQuote` is the rate locked for a converted attempt (D28). |
| GET `/api/v1/payments/exchange-rates?currency=VND` | PP §4.5 (D28) | SPA (public) | Display rate, VND per 1 USD, `source` `PAYPAL`, `VIETCOMBANK` or `FIXED`. `Cache-Control: max-age=60`. An estimate, never charged. Unknown currency: `404 CURRENCY_NOT_SUPPORTED`. |
| POST `/internal/v1/booking-payments` | booking-service README | Booking via Eureka | First pay-now attempt of an order. Not routed by the Gateway. |
| POST `/api/v1/bookings/{orderId}/payment-attempts` | HTTP-30 | SPA (customer), `Idempotency-Key` | A new PayPal attempt for the same unpaid order and hold (M2-31, below). The Gateway routes it here before the Booking route. |
| GET `/api/v1/payment-callbacks/paypal/return` | §5 callbacks | Browser from PayPal | Captures, then `303` to `<FRONTEND_BASE_URL>/payments/<paymentId>`. |
| GET `/api/v1/payment-callbacks/paypal/cancel` | §5 callbacks | Browser from PayPal | Closes an uncaptured attempt as `FAILED` / `PAYER_CANCELLED`, then the same `303`. |
| POST `/api/v1/payment-callbacks/paypal/webhook` | §5 callbacks | PayPal | Verified with PayPal, deduplicated by event ID, then settled by a PayPal query. |

The `payment-callbacks` routes are public on the Gateway (no customer token). The SPA page at `/payments/:paymentId`
shows a booking payment (M2-42) or a Premium payment (M2-35), based on the `businessType` of HTTP-29.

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
refuses with `422 AMOUNT_BELOW_MINIMUM`. A VND quote is listed by the USD it would be charged at the current rate
(below), so the USD 1.00 minimum applies to the converted amount.

## Paying a VND quote in USD (D28, M2-71)

A room keeps the currency of its city and PayPal charges USD only (VND is not a PayPal REST currency). `FxRates`
converts a quote in any currency listed under `cp.payment.fx.fixed-rates`; any other currency stays
`CURRENCY_NOT_SUPPORTED`.

- **Rate.** VND per 1 USD, read in the background so checkout never waits:
  1. PayPal's Currency Exchange API (`POST /v2/pricing/quote-exchange-rates`, base USD, quote VND) every
     `cp.payment.fx.refresh` (1 min), used until PayPal's `expiry_time`; the attempt keeps its `fx_id`. The CP
     sandbox app has the pricing scope but no FX contract: PayPal answers `422 CONTRACT_NOT_FOUND` for every pair
     (checked 29 Dec 2026), so this step gives no rate today.
  2. Vietcombank's public list (`pXML.aspx`), USD **Transfer** rate (the bank's buying rate for a USD transfer, so
     the USD paid converts back to at least the quoted VND), every 5 min (the bank allows one read per five
     minutes), used for `max-age` (30 min) after the last good read. 25,770 on 29 Dec 2026, 22:00.
  3. The fixed rate `FX_FIXED_VND_PER_USD`.
- **Amount.** `gatewayAmount = ceil(baseAmount / rate)` to the cent in exact decimal arithmetic: 1,143,000 VND at
  25,400 is US$45.00 and at 25,770 is US$44.36; 1,000,000 VND at 25,400 is US$39.38.
- **Lock.** The new attempt stores `charge_amount_minor`, `charge_currency`, `fx_rate`, `fx_source` and
  `fx_quote_id`. A retry with the same `attemptKey` and total reuses them; HTTP-30 starts a new attempt and takes
  the current rate.
- **Settlement and refunds.** A capture is verified against the stored charge. The winner event carries
  `fxRate` and `fxQuoteId`, refunds return the USD captured, and Booking forwards both in PP-04.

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
  `UNKNOWN_REQUIRES_RECONCILIATION` / `HOLD_ENDED_BEFORE_CAPTURE`, because an earlier POST may still land. The
  reconciliation sweep (below) keeps reading it.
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
  "merchantReference": "<orderId>", "paidAt": "2026-12-19T05:00:00Z", "fxRate": null, "fxQuoteId": null }
```

For a VND quote `amount` is the quote (`1143000 VND`), `gatewayAmount` the USD captured (`4500 USD`) and `fxRate`
the locked rate as a JSON number (`25400`).

The topic is CP-internal and is not on Machine 4 yet (auto-creation is off there); provision it with a CP-only ACL
together with the Booking consumer in M2-30. A second verified success for an order is recorded with
`LATE_SUCCESS_REQUIRES_COMPENSATION`, never becomes the winner and is refunded once (M2-31, below).

### Checkout over Kafka (M2-35)

Membership sends `payment.checkout.request` on `rs.cp.payment.checkout.request` with `purpose`, `purposeRefId`,
`customerId`, `attemptKey`, `paymentProvider`, `amount` and `payBy`. The reply is `payment.checkout.response` on
`rs.cp.payment.checkout.response`. The same `attemptKey` and fields return the same attempt.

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

## Retries, late success and reconciliation (M2-31)

Contract §1.5 and §8.4, D5a, D5b, D19, D20; M1 acceptance checks 2, 3 and 7.

### HTTP-30 · a new attempt for the same order

`POST /api/v1/bookings/{orderId}/payment-attempts` with `Idempotency-Key` (8–80 of `A–Z a–z 0–9 _ . : -`) and an
optional body `{ "paymentProvider": "PAYPAL" }`. Reply `202`, the HTTP-19 shape with the new attempt:

```json
{ "data": { "orderId": "…", "cpPaymentId": "<new>", "quoteId": "…", "paymentProvider": "PAYPAL",
  "orderStatus": "PAYMENT_PENDING", "paymentStatus": "PAYER_ACTION_REQUIRED",
  "checkoutUrl": "https://www.sandbox.paypal.com/checkoutnow?token=…", "expiresAt": "<hold expiry>" } }
```

1. Payment reads the order from Booking (`GET /internal/v1/booking-orders/{orderId}?customerId=`, Eureka, 2 s).
   Unknown or another customer's order: `404 ORDER_NOT_FOUND`. Booking unavailable:
   `503 BOOKING_TEMPORARILY_UNAVAILABLE`. The amount and `payBy` come from that order, never from the browser.
2. The key becomes the attempt key `retry:<key>`. The same key and order return the same attempt and PayPal order;
   the same key for another order is `409 IDEMPOTENCY_CONFLICT`.
3. A new key is refused with:
   - `409 QUOTE_EXPIRED`: the order is closed (decision B1), or the hold is no longer `HELD` or has passed `expiresAt`;
   - `409 PAYMENT_ALREADY_SUCCEEDED`: the order is paid (a winner exists or Booking is `PAYMENT_VERIFIED`);
   - `409 BOOKING_SUBMISSION_STARTED`: Booking has queued or sent PP-04;
   - `409 PAYMENT_ATTEMPT_IN_PROGRESS`: an earlier attempt is still open (waiting for the buyer on PayPal, pending
     or unknown).
4. **Reconcile before retry (D19).** When the open attempt has a pending, unknown or requested capture, Payment
   settles it with PayPal first. A capture PayPal declined frees the order for the new attempt; one PayPal completed
   makes it the winner, and the reply is `409 PAYMENT_ALREADY_SUCCEEDED`.
5. The order, `quoteId`, `quoteRequestId` and PP hold stay the same. Booking learns nothing about failed attempts, so
   no PP-10 follows one (D5a). Only the winner reaches Booking, as before.

### Late extra success (D5b)

The winner is still chosen under the per-order advisory lock with the one-winner index (§8.4 rule 4). Any later
verified `COMPLETED` capture of the same order is stored `SUCCEEDED` with `winner = false` and failure code
`LATE_SUCCESS_REQUIRES_COMPENSATION`. In the same transaction it gets its one `payment_refund` row
(`late-<paymentId>-v1`, reason `LATE_SUCCESS_REQUIRES_COMPENSATION`) and moves to `REFUND_PENDING`. It is never
published to Booking, so it can never cause a second PP-04. The sweep sends the refund with
`PayPal-Request-Id: cp-late-<paymentId>-v1` until PayPal answers definitively: `REFUNDED`, or `REFUND_FAILED` for a
manual check. HTTP-29 shows the attempt's status and failure code (Figma "We detected an extra payment").

With server-side capture, the one-open-attempt rule normally prevents a second charge: a new attempt starts only
after the earlier one is `FAILED` or `EXPIRED`, and CP closes an attempt only when no capture POST was sent or PayPal
answered it definitively. The refund above is the defence for the case that still happens.

### Late capture on a closed attempt (§8.4 "Late/duplicate successful callback")

A verified `PAYMENT.CAPTURE.COMPLETED` webhook for an attempt CP closed as `FAILED` or `EXPIRED` is not ignored:

1. Payment reads the capture named in the event from PayPal (`GET /v2/payments/captures/{id}`) and accepts it only
   when PayPal shows it under this attempt's PayPal order (`supplementary_data.related_ids.order_id`), as
   `COMPLETED`, with the attempt's amount and currency. The webhook body is only a hint.
2. Under the per-order advisory lock, like any other success (`SettlementService.recordLateCapture`):
   - another attempt already won (rule 2): the attempt becomes `SUCCEEDED`, `winner = false`, failure code
     `LATE_SUCCESS_REQUIRES_COMPENSATION`, gets its one `payment_refund` `late-<paymentId>-v1` and moves to
     `REFUND_PENDING` in the same transaction. The sweep sends the refund. Booking hears nothing.
   - no attempt has won (rules 1 and 3): it wins like any verified success and Booking gets
     `payment.attempt.succeeded`. Payment cannot see the hold or PP-04, so it does not refund on its own: Booking
     sends the one PP-04, PP accepts while the hold is valid or answers `REJECTED / QUOTE_EXPIRED` after it, and
     Booking then refunds (`refund-<orderId>-v1`, D20). No winner also means PP-04 was never sent.
3. PayPal unreachable, the capture still pending or refunded, shown under another order, or with another amount:
   `503 PAYMENT_PROVIDER_UNAVAILABLE`, the event stays unprocessed and PayPal delivers it again. An amount mismatch
   is logged as an error for a manual check and is never refunded automatically. A capture PayPal shows as declined
   or failed leaves the attempt closed and the event processed.
4. The same event ID is processed once. Another event ID for the same capture finds the attempt no longer closed and
   changes nothing, and `payment_refund` keeps one row per `operation_id`, so the charge is refunded once.

Only this path moves `FAILED`/`EXPIRED → SUCCEEDED` (`PaymentStatus.acceptsVerifiedLateCapture`);
`PaymentStatus.canMoveTo` still refuses it everywhere else.

### Reconciliation sweep (D19)

`ReconciliationSweep` runs every `cp.payment.reconciliation.interval` (15 s):

- It settles attempts in `PAYMENT_PENDING` or `UNKNOWN_REQUIRES_RECONCILIATION`, and capture requests left by a
  crashed worker (lease lapsed), through `SettlementService`. It only reads PayPal or repeats the same capture
  request ID, and after `payBy` it only reads the order. A capture that landed after the hold ended is verified and
  becomes the winner, so Booking sends PP-04 and PP decides; Booking refunds after `REJECTED / QUOTE_EXPIRED` (D20).
- It sends the pending late-success refunds.
- Each item waits `backoff` (10 s) after it was last touched, doubled after every answer that settles nothing, up to
  `max-backoff` (10 min); `batch` (20) items per run. An attempt with `HOLD_ENDED_BEFORE_CAPTURE` is asked every
  10 min until PayPal shows a capture or a person closes it.

## Physical data model (`payment_db`, Flyway through V8)

| Table | Purpose |
| --- | --- |
| `payment_transaction` | One row per attempt: caller key and hash, amount, `pay_by`, PayPal order and capture, status, exact failure, winner |
| `payment_gateway_event` | Verified PayPal webhook deliveries by event ID, with the attempt they settled |
| `payment_refund` | V3: the one refund of a booking's winning capture, keyed by Booking's `operationId`. V4: also the one refund of a late extra success (`late-<paymentId>-v1`); `reason_code` CHECK `BOOKING_REJECTED` or `LATE_SUCCESS_REQUIRES_COMPENSATION` |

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
- V4 (M2-31): `payment_transaction.reconcile_attempts` and `next_reconcile_at` for the sweep (partial index on the
  open capture statuses); `payment_refund.reason_code` CHECK and a partial index on pending refunds.
- Apply the operation and escrow migrations V5–V7 (#138, #139, #143) before rolling out V8 to shared databases.
- V8 (M2-71, D28): `payment_transaction.charge_amount_minor`, `charge_currency`, `fx_rate`, `fx_source`
  (`PAYPAL`/`VIETCOMBANK`/`FIXED`) and `fx_quote_id`, backfilled from the amount for existing rows. A CHECK keeps an unconverted
  attempt without a rate and a converted one with a positive rate and its source.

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
| `cp.payment.fx.fixed-rates.VND` | `FX_FIXED_VND_PER_USD` | `25400` VND per 1 USD (matches the Figma examples). Used whenever PayPal has no valid rate |
| `cp.payment.fx.vietcombank.enabled` / `max-age` | `FX_VIETCOMBANK_ENABLED` / `FX_VIETCOMBANK_MAX_AGE` | `true` / `30m`: Vietcombank USD transfer rate between PayPal and the fixed rate; read every 5 min |
| `cp.payment.fx.paypal-quotes` / `refresh` | `FX_PAYPAL_QUOTES` / `FX_REFRESH` | `true` / `1m`: background PayPal Currency Exchange reads, so a new attempt locks PayPal's current rate |
| `cp.payment.capture-margin` | | `2s`: no capture POST is sent closer than this to `payBy` |
| `cp.payment.capture-lease` | | `30s`: how long one worker owns the right to send a capture |
| `cp.payment.reconciliation.interval` / `backoff` / `max-backoff` / `batch` | | `15s` / `10s` / `10m` / `20` (M2-31 sweep) |
| `spring.kafka.consumer.group-id` | | `rs.cp.payment` (Machine 4 grants CP groups by prefix) |

Register the webhook in the PayPal app for at least `CHECKOUT.ORDER.APPROVED`, `PAYMENT.CAPTURE.COMPLETED`,
`PAYMENT.CAPTURE.PENDING`, `PAYMENT.CAPTURE.DENIED` and `PAYMENT.CAPTURE.DECLINED`. PayPal needs a public HTTPS URL,
for example `https://staging.roomscanner.site/api/v1/payment-callbacks/paypal/webhook` once Payment is deployed
there. Without a webhook the return link still captures; webhooks settle pending and unknown captures.

## Verification

Run `mvn -B -pl payment-service -am verify` from `backend` with JDK 21 and Docker. `PaymentFlowTests` starts
PostgreSQL with `infra/postgres/init-shared.sh` and a local server that plays PayPal (OAuth, Orders v2, Payments v2
and webhook verification, honouring `PayPal-Request-Id`).
