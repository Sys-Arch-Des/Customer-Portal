# Payment core (M2-19, M2-30, M2-31, M2-40, M2-41, M2-48, M2-71)

Payment owns the PayPal merchant integration. It opens pay-now checkouts for Booking, captures approved PayPal
orders server-side, verifies webhooks and tells Booking about the one winning payment of each order. PayPal is the
only gateway (D4, 19 Dec). Escrow is designed in [ESCROW.md](ESCROW.md); M2-41 implements its capture part
(rules 1, 5 and 6, [below](#escrow-capture-m2-41)), behind a flag that is off by default. Release to the provider
(rule 2) and the refund guard and deadline (rule 4) are a later card.

| Route | Contract | Caller | Behaviour |
| --- | --- | --- | --- |
| GET `/api/v1/payments/providers` | HTTP-28 | SPA (customer) | BOOKING: `quoteId` (required) priced from Booking's stored quote. MEMBERSHIP: `currency`. Optional `country`. `unavailableReason` when empty. |
| GET `/api/v1/payments/{paymentId}` | HTTP-29 | SPA (customer) | The customer's own attempt; another customer's ID is `404`. `fxQuote` is the rate locked for a converted attempt (D28). |
| GET `/api/v1/payments/exchange-rates?currency=VND` | PP §4.5 (D28) | SPA (public) | Display rate, VND per 1 USD, `source` `PAYPAL`, `VIETCOMBANK` or `FIXED`. `Cache-Control: max-age=60`. An estimate, never charged. Unknown currency: `404 CURRENCY_NOT_SUPPORTED`. |
| Kafka `rs.cp.payment.checkout.request` | booking-service README | Booking via Kafka | First attempt of an order, pay-now or escrow (M2-41). Not routed by the Gateway. |
| POST `/api/v1/bookings/{orderId}/payment-attempts` | HTTP-30 | SPA (customer), `Idempotency-Key` | A new PayPal attempt for the same unpaid order and hold (M2-31, below). The Gateway routes it here before the Booking route. |
| GET `/api/v1/payment-callbacks/paypal/return` | §5 callbacks | Browser from PayPal | Captures, then `303` to `<FRONTEND_BASE_URL>/payments/<paymentId>`. |
| GET `/api/v1/payment-callbacks/paypal/cancel` | §5 callbacks | Browser from PayPal | Closes an uncaptured attempt as `FAILED` / `PAYER_CANCELLED`, then the same `303`. |
| POST `/api/v1/payment-callbacks/paypal/webhook` | §5 callbacks | PayPal | Verified with PayPal, deduplicated by event ID, then settled by a PayPal query. |
| Kafka `rs.cp.payment.command.request` → `rs.pp.payment.command.response` | PP-09 | PP Booking | `payment.operation.request` → `payment.operation.acknowledged` (M2-40, below). No Gateway route. |
| Kafka → `rs.pp.payment.command.result` | CP-05 | PP | `payment.operation.result`, one per `operationId` (M2-40). |

The `payment-callbacks` routes are public on the Gateway (no customer token). The SPA page at `/payments/:paymentId`
shows a booking payment (M2-42) or a Premium payment (M2-35), based on the `businessType` of HTTP-29.

## Adapter registry (HTTP-28)

`cp.payment.providers.<code>` lists purposes, currencies, countries, capabilities and minimum totals. A
combination is offered only when the entry is enabled and its adapter has credentials, so HTTP-28 never lists what
checkout would refuse. The PayPal entry offers `BOOKING` and `MEMBERSHIP` in USD for VN and TH, with capability
`PAY_NOW`, `REFUND` and `RETURN_PAYOUT` (the PP-09 operations of M2-40). `AUTHORIZE` and `CAPTURE` (M2-41) are
listed only when `PAYPAL_CAPABILITIES` adds them, together with `ESCROW_ENABLED=true`; HTTP-28 then shows them too.
The escrow release joins with the release card. A PP-09 `REFUND` or `RETURN_PAYOUT` for a provider
whose entry lacks the capability ends `UNSUPPORTED` / `CAPABILITY_NOT_ENABLED`.
For BOOKING, HTTP-28 takes `quoteId` and reads that quote's total, currency and hold from Booking
(Kafka `rs.cp.booking.quote.request`, 2 s timeout), never from the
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
3. Create the PayPal order (`intent=CAPTURE`, or `intent=AUTHORIZE` for escrow (M2-41),
   `PayPal-Request-Id: cp-<paymentId>-create`, return and cancel URLs
   under `PAYMENT_CALLBACK_BASE_URL`). No answer from PayPal: `503 PAYMENT_PROVIDER_UNAVAILABLE` with
   `Retry-After: 10`. The attempt stays `CREATED`, and Booking's retry with the same key reuses PayPal's first
   order. A PayPal refusal: `FAILED` and `422 PAYMENT_PROVIDER_REJECTED`, replayed for that key.
4. `201` with `cpPaymentId`, `paymentStatus: PAYER_ACTION_REQUIRED`, the PayPal `checkoutUrl` and
   `expiresAt` (= `payBy`).

## Settlement

The return link, the cancel link and verified webhooks all go through `SettlementService`:

| PayPal answer | Status | Notes |
| --- | --- | --- |
| Capture `COMPLETED`, same amount and currency | `SUCCEEDED` (escrow: `CAPTURED_HELD`) | First success of the order is the winner; outbox event below. |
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
`paymentStatus` is `SUCCEEDED` for pay-now and `CAPTURED_HELD` for an escrow capture (M2-41); Booking sends it
unchanged as PP-04 `paymentStatus` (contract §8.5 R7).

Provision `rs.cp.payment.events` with CP-only permissions using the
[Machine 4 runbook](../../deploy/machine4/README.md) before starting consumers. Auto-creation is disabled.
A second verified success for an order is recorded with
`LATE_SUCCESS_REQUIRES_COMPENSATION`, never becomes the winner and is refunded once (M2-31, below).

### Checkout over Kafka (M2-35, M2-70)

One Payment listener handles both purposes on the same topics. `BOOKING` passes `orderId` and stay details
for escrow, and expects `data.status` and `data.body` so Booking can distinguish a refusal from an unknown
outcome. `MEMBERSHIP` is pay-now only and expects the checkout in `data` or a refusal in `error`.

Three partitions and three listener threads allow three simultaneous checkouts; requests on the same
partition still wait for each other. If slow PayPal calls cause 503s, check consumer lag and the `ageMs`
warning first. Booking requests at least five seconds old are skipped, so keep the host clocks in sync.
If capacity is the bottleneck, increase the partition count and listener concurrency together.

Membership sends `payment.checkout.request` on `rs.cp.payment.checkout.request` with `purpose`, `purposeRefId`,
`customerId`, `attemptKey`, `paymentProvider`, `amount` and `payBy`. The reply is `payment.checkout.response` on
`rs.cp.payment.checkout.response`. The same `attemptKey` and fields return the same attempt.

### Refund after a definitive PP rejection (M2-30)

Kafka `rs.cp.payment.refund.request` (Booking only, no Gateway route):

```json
{ "operationId": "refund-<orderId>-v1", "orderId": "…", "amount": { "amount": 4500, "currency": "USD" },
  "reasonCode": "BOOKING_REJECTED" }
```

- Only the order's winning attempt is refundable, only in full (`422 REFUND_AMOUNT_MISMATCH`), and only under one
  `operationId` per payment (`409 IDEMPOTENCY_CONFLICT`). Another order's payment answers `404`. An escrow winner
  (`CAPTURED_HELD`) is refunded the same way (M2-41).
- The `payment_refund` row is committed before PayPal is called. PayPal gets `PayPal-Request-Id: cp-<operationId>`,
  so a retry after a timeout or crash returns PayPal's first refund (`POST /v2/payments/captures/{id}/refund`).
- Reply `200` with `status`: `PENDING` (no definitive answer yet; Booking asks again with the same operationId),
  `SUCCEEDED` (`refundReference` is PayPal's refund ID) or `FAILED` (`failureCode` is PayPal's issue). The attempt
  moves `SUCCEEDED | CAPTURED_HELD → REFUND_PENDING → REFUNDED | REFUND_FAILED`. A refund already made in the PayPal dashboard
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

1. Payment reads the order from Booking (Kafka `rs.cp.booking.order.request`, 2 s).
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

## PP-09 and CP-05 (M2-40)

Contract §8.8, §8.13, D9, D17; PP contract §4.9 and §4.11; SRS CP-MONEY-M02–M03. PP decides the business outcome of an
accepted booking; Payment executes the PSP operation once per `operationId` and reports one final result.

**Intake.** `PaymentOperationListener` consumes `rs.cp.payment.command.request` (group `rs.cp.payment`). The inbox
(by `messageId`), the stored command and its acknowledgement commit in one transaction, so a broker redelivery is
dropped and a PP resend (new `messageId`, same `operationId`) gets the stored state again.

1. The payload of §8.8 is checked: `operationId` (1–120) and `idempotencyKey` (1–160) of `A–Z a–z 0–9 . _ : -`,
   `orderId` and `cpPaymentId` UUIDs, `bookingId`, `providerId`, `paymentProvider`, `operation` (§1.4
   `PaymentOperation`), `amount` `{amount: integer ≥ 0, currency}`; `originalCaptureReference` is required for
   `REFUND`. Anything else is a reply `{"error":{"code":"VALIDATION_ERROR","retryable":false}}`.
2. The command is stored in `payment_operation` with the SHA-256 of the whole payload. The same `operationId` and
   payload replays the stored state; the same `operationId` or `idempotencyKey` with another payload is a reply
   `{"error":{"code":"IDEMPOTENCY_CONFLICT","retryable":false}}` and changes nothing.
3. The acknowledgement goes to `rs.pp.payment.command.response` through the outbox, keyed by `operationId`, with
   the request's `correlationId` and `attempt`:
   `{"data":{"operationId","idempotencyKey","status","providerOperationReference","failureCode"}}`. A new
   `REFUND` or `RETURN_PAYOUT` is acknowledged `PENDING`; the operation then runs right after the commit.

**Binding check (R4).** Before any PSP call Payment reads Booking's
Kafka `rs.cp.booking.binding.request` (2 s), which answers
`{orderId, bookingId, customerId, platformId, providerId, cpPaymentId, paymentProvider, totalAmount, reservationStatus, orderStatus}`
or `404 BINDING_NOT_FOUND`.

| Check | Result |
| --- | --- |
| `404`, `5xx` or timeout | stays `PENDING`; the sweep asks Booking again. The PSP is never called. |
| `orderId`, `bookingId`, `cpPaymentId`, `providerId` or `paymentProvider` differ from the binding | `FAILED` / `BINDING_MISMATCH` |
| `cpPaymentId` is not the order's winning capture, or `originalCaptureReference` is another capture | `FAILED` / `BINDING_MISMATCH` |
| `RELEASE` booking total differs from the original room price, or gateway amount or currency is missing | `FAILED` / `BINDING_MISMATCH` |
| `RELEASE` below the full capture in the same currency (positive amount) | `FAILED` / `RELEASE_NOT_ALLOWED` |
| Currency differs from the capture | `FAILED` / `CURRENCY_MISMATCH` |
| `amount` ≤ 0 or above the captured amount | `FAILED` / `AMOUNT_EXCEEDS_CAPTURE` |
| The winner has an M2-30 refund, a full refund, or another `REFUND`/`RETURN_PAYOUT` that succeeded or was sent | `FAILED` / `ALREADY_RETURNED` |

The binding's `platformId` is stored with the operation for retries. The checks run under the order's advisory lock,
so two operations of one payment cannot both pass.

**Operations.**

| `operation` | What Payment does | Final result |
| --- | --- | --- |
| `REFUND` | `POST /v2/payments/captures/{capture}/refund` with `PayPal-Request-Id: cp-<operationId>`, full or partial. A full refund moves the payment `SUCCEEDED` or `CAPTURED_HELD` (escrow, M2-41) `→ REFUND_PENDING → REFUNDED / REFUND_FAILED`; a partial one leaves its status and is tracked on the operation only. | `SUCCEEDED` with the PayPal refund ID; `FAILED` with PayPal's issue. PayPal `PENDING` stays `PENDING`; no answer is `UNKNOWN_REQUIRES_RECONCILIATION`, and the sweep repeats the same request ID. |
| `RETURN_PAYOUT` | Needs an `ACTIVE` `provider_account` for `(platformId, providerId, PAYPAL, RETURN_SOURCE)`. Payment gets a token for that provider's own PayPal app and sends `POST /v1/payments/payouts` with `sender_batch_id = cp-<operationId>` (also `PayPal-Request-Id`), one item `recipient_type: PAYPAL_ID`, receiver = PayPal payer ID of the winning capture. The payment status does not change: this is a separate transfer, not a refund. | Item `SUCCESS`: `SUCCEEDED` with the `payout_item_id`. `FAILED`, `DENIED`, `BLOCKED`, `RETURNED`, `REFUNDED`, `REVERSED`: `FAILED` with the item's `errors.name`. `PENDING`, `UNCLAIMED`, `ONHOLD`: `PENDING`, read again with `GET /v1/payments/payouts/{batch_id}`. No answer: `UNKNOWN_REQUIRES_RECONCILIATION`; the sweep repeats the POST with the same IDs (PayPal replays it, or refuses the reused `sender_batch_id` with a link to the first batch, which is then read). No account or a `DISABLED` one: `UNSUPPORTED` / `PROVIDER_ACCOUNT_NOT_REGISTERED`. An escrow capture (`CAPTURED_HELD`): `UNSUPPORTED` / `ESCROW_REFUND_ONLY`, because held funds go back by `REFUND` (ESCROW.md rule 4). |
| `VOID` | Nothing: pay-now never authorizes, and an escrow authorization is captured before PP-04 (CP voids an uncaptured one itself, M2-41). | `UNSUPPORTED` / `NO_AUTHORIZATION` |
| `RELEASE` | Full approved escrow capture to the active RELEASE_PAYEE via the platform PayPal app. | Poll the payout item until final. A refund guard prevents further release. |
| `PAYOUT` | D17. The provider withdraws to their bank outside CP. | `UNSUPPORTED` / `ESCROW_NOT_ENABLED` |
| `QUERY` | Nothing; PP resends PP-09 with the same `operationId` to read the state. | `UNSUPPORTED` / `QUERY_NOT_SUPPORTED` |

The payer ID comes from `payer.payer_id` of PayPal's capture or order reply and is stored in
`payment_transaction.payer_reference` when the payment settles. For a payment captured before M2-40 it is read once
with `GET /v2/checkout/orders/{id}`; none there is `FAILED` / `PAYER_NOT_FOUND`. A registry row whose secret file is
missing, or a provider app PayPal refuses a token for, keeps the operation open (nothing was sent) and logs an error.

**CP-05.** Every final status (`SUCCEEDED`, `FAILED`, `UNSUPPORTED`) is written with its one
`payment.operation.result` to `rs.pp.payment.command.result` in the same transaction, keyed by `operationId`, with the
PP-09 `correlationId` and no `attempt`:

```json
{ "operationId": "op-return-1", "idempotencyKey": "pp-booking-b-1-return-v1", "orderId": "…", "bookingId": "b-1",
  "cpPaymentId": "…", "paymentProvider": "PAYPAL", "operation": "RETURN_PAYOUT",
  "sourceAccountOwner": "PP_PROVIDER_ACCOUNT", "providerId": "p-1", "providerOperationReference": "<payout item ID>",
  "amount": 12000, "currency": "USD", "status": "SUCCEEDED", "failureCode": null,
  "completedAt": "2026-12-24T10:00:00Z" }
```

`amount` is in minor units of `currency`, the flat field list of §8.8. `providerOperationReference` is `null` when CP
decided without a PSP call. Its meaning follows `operation` (refund ID or payout item ID), so references of different
operations never overwrite one another. The update that sets the final status only applies to an open row, so a
second CP-05 cannot be written.

**Sweep.** `ReconciliationSweep` also retries `PENDING` and `UNKNOWN_REQUIRES_RECONCILIATION` operations with the same
`backoff` / `max-backoff` / `batch` settings: a binding that had not arrived is asked again, a refund repeats its
request ID, a payout reads its batch or repeats its `sender_batch_id`. Only the worker holding the operation's lease
(`cp.payment.provider-accounts.operation-lease`, 60 s) calls Booking or PayPal.

### Provider account registry (§8.8)

Team 13 sends one JSON file over the private channel:

```json
{ "platformCode": "platform-14",
  "accounts": [
    { "providerId": "p-1", "gateway": "PAYPAL", "purpose": "RETURN_SOURCE",
      "data": { "clientId": "…", "clientSecret": "…" } },
    { "providerId": "p-1", "gateway": "PAYPAL", "purpose": "RELEASE_PAYEE", "status": "ACTIVE",
      "data": { "receiver": "front-desk@hotel.example", "receiverType": "EMAIL" } } ] }
```

Load it on the host that runs Payment, then delete the file:

```sh
docker compose --profile apps run --rm \
  -v "$PWD/accounts.json:/run/import/accounts.json:ro" \
  -e PROVIDER_ACCOUNT_IMPORT_FILE=/run/import/accounts.json -e PROVIDER_ACCOUNT_IMPORT_ONLY=true payment-service
```

- The whole file is checked first: `platformCode`, `providerId`, `gateway` `PAYPAL`, `purpose`, `status`
  (`ACTIVE` default, or `DISABLED`), and the data of each purpose. One wrong entry refuses the file.
- `RETURN_SOURCE` credentials go to `PROVIDER_ACCOUNT_SECRETS_DIR` (compose: volume `payment-provider-secrets`), one
  file per account with mode 600, written atomically. `payment_db` keeps only the file name (`secret_ref`) and the
  last four characters of the client ID (`masked_reference`).
- `RELEASE_PAYEE` stores the receiver and its type (used by escrow `RELEASE`, M2-49); masked to its last four
  characters in every output.
- Each entry is an upsert keyed by `(platform_code, pp_provider_id, gateway, purpose)`: the same file changes
  nothing. `DISABLED` without data keeps the row and its references, so past operations stay explainable.
- The run logs one line per key with the masked reference only, for example
  `platform-14/p-1/PAYPAL/RETURN_SOURCE ACTIVE ****7Q2X`; send those lines to Team 13. Secrets are never logged.

## Escrow capture (M2-41)

ESCROW.md rules 1, 5 and 6; contract §1.4 (`CAPTURED_HELD`), §8.5 R7, §8.15, D6, D17; SRS CP-MONEY-U04 operations 1–2.
Issue [#65](https://github.com/Sys-Arch-Des/Customer-Portal/issues/65).

**When escrow applies.** Pay-now stays the default. `CaptureModePolicy` chooses escrow for an order's first attempt
only when all of these hold:

1. `cp.payment.escrow.enabled` is `true` (`ESCROW_ENABLED`, default `false`);
2. the PayPal entry lists `AUTHORIZE` and `CAPTURE` (`PAYPAL_CAPABILITIES`) and has credentials;
3. Booking sent `platformCode`, `providerId` and `checkIn`, and `provider_account` has an `ACTIVE` `RELEASE_PAYEE`
   for `(platformCode, providerId, PAYPAL)`;
4. check-in is at most `cp.payment.escrow.max-days-to-check-in` (150) days after today (UTC).

Any condition off, or a Booking that does not send the stay fields, is pay-now. The mode is stored in
`payment_transaction.capture_mode` when the attempt is first claimed. An HTTP-30 attempt keeps the mode of the
order's first attempt (Booking's order read now also returns `platformCode`, `providerId` and `checkIn`, used only
when the order has no attempt yet). It falls back to pay-now only when escrow itself was switched off (flag or
capability), never because the payee or the date would now answer differently.

**Request hash.** The hash of Kafka `rs.cp.payment.checkout.request` is unchanged: order, customer, provider, amount,
currency and `payBy`. `capture_mode` is decided by CP on the first claim and replayed from the stored row, and
`platformCode`, `providerId` and `checkIn` are fixed by `orderId`. Adding them would turn Booking's retry of a key
stored before M2-41 (same body plus the new fields) into `409 IDEMPOTENCY_CONFLICT`; leaving them out keeps every
existing key replayable and still refuses a key reused for another amount or hold.

**Flow.** Every step uses the capture lease of M2-31 and the capture margin: a POST is sent only while at least
`capture-margin` of the hold is left, checked again after an OAuth refresh.

| Step | PayPal call | `PayPal-Request-Id` |
| --- | --- | --- |
| Open | `POST /v2/checkout/orders` with `intent=AUTHORIZE` | `cp-<paymentId>-create` |
| Approval (return link, `CHECKOUT.ORDER.APPROVED`, sweep) | `POST /v2/checkout/orders/{id}/authorize` → authorization ID (`psp_authorization_reference`, `authorized_at`) | `cp-<paymentId>-authorize` |
| Capture, right after | `POST /v2/payments/authorizations/{id}/capture`, body `{"amount":…, "final_capture": true}` | `cp-<paymentId>-capture` |
| Hold ended before a confirmed capture | `POST /v2/payments/authorizations/{id}/void` | `cp-<paymentId>-void` |
| Reconciliation | `GET /v2/checkout/orders/{id}` (authorization and captures), `GET /v2/payments/authorizations/{id}`, `GET /v2/payments/captures/{id}` | – |

| PayPal answer | Status | Notes |
| --- | --- | --- |
| Capture `COMPLETED`, same amount and currency | `CAPTURED_HELD` | The winner under the same advisory lock and one-winner index; `payment.attempt.succeeded` with `paymentStatus: CAPTURED_HELD`. HTTP-29 shows `CAPTURED_HELD` and `authorizedAt`. |
| Capture `PENDING` | `PAYMENT_PENDING` | Settled by a verified `PAYMENT.CAPTURE.*` webhook (linked by order ID) or the sweep's capture query. |
| Capture `DECLINED`/`FAILED`, 422 such as `INSTRUMENT_DECLINED`, or a denied authorization | `FAILED` | Never reaches Booking. CP voids the authorization afterwards so the buyer's funds are not held. HTTP-30 may retry while the hold is valid, again as escrow. |
| Authorize or capture timeout, 5xx | `UNKNOWN_REQUIRES_RECONCILIATION` | The sweep repeats the same request ID inside the window. |
| Authorization `PENDING` | `UNKNOWN_REQUIRES_RECONCILIATION` | The sweep reads the authorization; `CREATED` then captures. |
| Hold ended, nothing authorized | `EXPIRED` / `CHECKOUT_EXPIRED` | No authorize is ever sent after the window. An authorize answer lost before the hold ended is looked up on the order; none there is `EXPIRED`. |
| Hold ended after authorization, no confirmed capture | `EXPIRED` / `HOLD_ENDED_AUTHORIZATION_VOIDED` | CP voids the authorization; no money moved, no event, no PP-04. Also when a capture POST timed out: voiding is safe, because PayPal refuses to void a captured authorization. |
| Void refused with `AUTHORIZATION_ALREADY_CAPTURED` | as the capture on the order | CP reads the order and verifies the capture. One that completed becomes the winner after the hold, and PP decides (D20). |
| Void without an answer | `UNKNOWN_REQUIRES_RECONCILIATION` / `HOLD_ENDED_BEFORE_CAPTURE` | The sweep sends the same void again. |

The expiry sweep never closes an escrow attempt with an authorize request or an authorization; the reconciliation
sweep (which now also picks escrow attempts whose authorize or capture request was left by a crashed worker) voids
it instead. `PAYMENT.AUTHORIZATION.*` webhooks are only recorded; the capture events settle as before.

**Held funds.** A late extra escrow capture is stored `CAPTURED_HELD` with `winner = false` and refunded once, as in
M2-31. The rejection refund (M2-30), PP-09 `REFUND` (M2-40) and the late-success refund accept a `CAPTURED_HELD`
winner. PP-09 `RETURN_PAYOUT` for it is `UNSUPPORTED` / `ESCROW_REFUND_ONLY`. See ESCROW.md for release and bank withdrawal.

**Status moves added.** `PAYER_ACTION_REQUIRED`, `PAYMENT_PENDING` and `UNKNOWN_REQUIRES_RECONCILIATION` →
`CAPTURED_HELD`; `CAPTURED_HELD → REFUND_PENDING`; `UNKNOWN_REQUIRES_RECONCILIATION → EXPIRED`, taken only after
PayPal confirmed the void (or that the order has no authorization), never by the clock.

**Not verified in the PayPal sandbox yet.** The stub follows PayPal's documented shapes. Check in the sandbox before
switching escrow on: that `GET /v2/checkout/orders/{id}` of an `AUTHORIZE` order lists the authorization's capture
under `purchase_units[0].payments.captures`, the 422 issue names of a void after capture
(`AUTHORIZATION_ALREADY_CAPTURED`, `PREVIOUSLY_CAPTURED`) and of a second authorize (`ORDER_ALREADY_AUTHORIZED`), and
that the void answers `204`.

## Physical data model (`payment_db`, Flyway through V8)

| Table | Purpose |
| --- | --- |
| `payment_transaction` | One row per attempt: caller key and hash, amount, `pay_by`, `capture_mode`, PayPal order, authorization (escrow) and capture, status, exact failure, winner |
| `payment_gateway_event` | Verified PayPal webhook deliveries by event ID, with the attempt they settled |
| `payment_refund` | V3: the one refund of a booking's winning capture, keyed by Booking's `operationId`. V4: also the one refund of a late extra success (`late-<paymentId>-v1`); `reason_code` CHECK `BOOKING_REJECTED` or `LATE_SUCCESS_REQUIRES_COMPENSATION` |
| `payment_operation` | V5: one PP-09 command by `operation_id` (unique `idempotency_key`, `request_hash`), the bound `platform_id`, the winning `payment_id`, `psp_requested_at`, `psp_batch_reference`, one `provider_operation_reference`, status, failure code, lease, retry backoff, and the CP-05 `result_message_id` |
| `provider_account` | V5: provider PSP accounts by `(platform_code, pp_provider_id, gateway, purpose)`; `RETURN_SOURCE` has `secret_ref`, `RELEASE_PAYEE` has `receiver` and `receiver_type`; `masked_reference`; `ACTIVE` or `DISABLED` |

Constraints: `UNIQUE (customer_id, idempotency_key)`, PayPal order and capture IDs unique per gateway, one winner per
order (partial unique index) and one open attempt per order (partial unique index on the open statuses).

Differences from the ERD page "CP · Payments · Planned", to be applied with the ERD update:

- `gateway` CHECK is `PAYPAL` only, and the page title and notes still mention VNPAY.
- `status` CHECK includes `CAPTURED_HELD` (contract §1.4, R7).
- New columns `pay_by`, `checkout_url`, `capture_requested_at`, `psp_capture_reference`, `gateway_amount_minor`,
  `gateway_currency` and `winner` on `payment_transaction`. The ERD keeps the capture fields on
  `payment_operation`, which M2-19 does not create (refunds and payouts arrive with M2-30 and M2-40).
- `escrow_state` and `settlement_mode` are not created: M2-41 uses `capture_mode` (`PAY_NOW`/`ESCROW`, V2) and the
  payment status (`CAPTURED_HELD`) instead. The release state joins with the release card.
- New table `payment_gateway_event` replaces `payment_operation.gateway_event_id` for webhook deduplication.
- V4 (M2-31): `payment_transaction.reconcile_attempts` and `next_reconcile_at` for the sweep (partial index on the
  open capture statuses); `payment_refund.reason_code` CHECK and a partial index on pending refunds.
- V5 (M2-40), for the M2-26 ERD update: `payment_transaction.payer_reference` (PayPal payer ID). New table
  `payment_operation` for PP-09 only: the ERD's capture fields stay on `payment_transaction`, and one
  `provider_operation_reference` plus `operation` replaces separate refund, return, release and payout reference
  columns. New table `provider_account` (§8.8 registry) with `secret_ref` and `masked_reference` instead of any
  credential column. `payment_operation.operation` CHECK lists all six §1.4 values; its status CHECK is §1.4
  `PaymentOperationStatus`.
- V6 (M2-41): `payment_transaction.psp_authorization_reference` (unique per gateway, only for `ESCROW`) and
  `authorize_requested_at`; the existing `authorized_at` is now written. The reconciliation index also covers
  `PAYER_ACTION_REQUIRED` with `authorize_requested_at`, and a new index on `(purpose, purpose_ref_id, created_at)`
  reads an order's first mode. For the ERD: these two columns on `payment_transaction`; the authorization reference
  replaces the planned `payment_operation` authorization field.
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
| `cp.payment.premium-price` | | `amount: 10000`, `currency: USD`. Must match the price Membership charges (M2-35) |
| `cp.payment.fx.fixed-rates.VND` | `FX_FIXED_VND_PER_USD` | `25400` VND per 1 USD (matches the Figma examples). Used whenever PayPal has no valid rate |
| `cp.payment.fx.vietcombank.enabled` / `max-age` | `FX_VIETCOMBANK_ENABLED` / `FX_VIETCOMBANK_MAX_AGE` | `true` / `30m`: Vietcombank USD transfer rate between PayPal and the fixed rate; read every 5 min |
| `cp.payment.fx.paypal-quotes` / `refresh` | `FX_PAYPAL_QUOTES` / `FX_REFRESH` | `true` / `1m`: background PayPal Currency Exchange reads, so a new attempt locks PayPal's current rate |
| `cp.payment.capture-margin` | | `2s`: no capture POST is sent closer than this to `payBy` |
| `cp.payment.capture-lease` | | `30s`: how long one worker owns the right to send a capture (escrow: also authorize and void) |
| `cp.payment.escrow.enabled` | `ESCROW_ENABLED` | `false`: every checkout is pay-now (M2-41) |
| `cp.payment.escrow.max-days-to-check-in` | | `150`: a later check-in is pay-now (ESCROW.md rule 4) |
| `cp.payment.providers.paypal.capabilities` | `PAYPAL_CAPABILITIES` | `PAY_NOW,REFUND,RETURN_PAYOUT`; add `AUTHORIZE,CAPTURE` for escrow |
| `cp.payment.reconciliation.interval` / `backoff` / `max-backoff` / `batch` | | `15s` / `10s` / `10m` / `20` (M2-31 sweep) |
| `spring.kafka.consumer.group-id` | | `rs.cp.payment` (Machine 4 grants CP groups by prefix) |
| `cp.payment.operation-listener.enabled` | | `true`: the PP-09 consumer (off in tests) |
| `cp.payment.provider-accounts.secrets-dir` | `PROVIDER_ACCOUNT_SECRETS_DIR` | Secret store for provider app credentials. Empty: no `RETURN_SOURCE` can be loaded |
| `cp.payment.provider-accounts.import-file` / `import-only` | `PROVIDER_ACCOUNT_IMPORT_FILE` / `PROVIDER_ACCOUNT_IMPORT_ONLY` | Team 13's file, loaded on start; `true` exits after the load |
| `cp.payment.provider-accounts.operation-lease` | | `60s`: one worker owns a PP-09 operation's Booking and PayPal calls |

Machine 4 needs, for M2-40: topic `rs.cp.payment.command.request` readable by CP group `rs.cp.payment` (PP writes),
and `rs.pp.payment.command.response` and `rs.pp.payment.command.result` writable by CP. They are in the shared index
(§3); check the ACLs before the joint test.

Register the webhook in the PayPal app for at least `CHECKOUT.ORDER.APPROVED`, `PAYMENT.CAPTURE.COMPLETED`,
`PAYMENT.CAPTURE.PENDING`, `PAYMENT.CAPTURE.DENIED` and `PAYMENT.CAPTURE.DECLINED`. Escrow needs no other event:
`PAYMENT.AUTHORIZATION.*` deliveries are recorded and otherwise ignored. PayPal needs a public HTTPS URL,
for example `https://staging.roomscanner.site/api/v1/payment-callbacks/paypal/webhook` once Payment is deployed
there. Without a webhook the return link still captures; webhooks settle pending and unknown captures.

## Verification

Run `mvn -B -pl payment-service -am verify` from `backend` with JDK 21 and Docker. `PaymentFlowTests` starts
PostgreSQL with `infra/postgres/init-shared.sh` and a local server that plays PayPal (OAuth, Orders v2, Payments v2
and webhook verification, honouring `PayPal-Request-Id`). `PaymentOperationTests` (M2-40) adds Payouts v1 with a
second OAuth client for the provider app, and a Booking stub for the binding; it calls the PP-09 listener with the
wire JSON and reads replies and CP-05 from the outbox. `EscrowFlowTests` (M2-41) runs with escrow on and the stub's
Orders v2 authorize and Payments v2 authorization capture, void and show; `CaptureModePolicyTests` covers each
escrow condition.

### M2-48 release and refund

V7 adds payment_transaction.escrow_refund_guard and payment_operation.release_payload. The latter contains
the destination and must be protected as personal data. Never log it. A partial unique index permits one active
or successful release per payment. The capture remains the payment of record. CP-05 reports the transfer separately.
Reconciliation reuses the stored body and sender batch ID. After 30 days without a batch ID, reconcile manually
against the platform merchant account before taking further action. The refund deadline derives from captured_at
plus 180 days. A waiting refund raises an error log in the last 14 days. No new cron or secret is required.
