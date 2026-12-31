# Booking core (M2-20, M2-30, M2-40, M2-41, M2-43)

The Gateway forwards these routes to Booking on port 8005. All of them need a signed-in customer: Booking trusts
the verified `X-User-Id` and `X-User-Role` headers that the Gateway injects (M2-18). Keep port 8005 private.

| Route under `/api/v1` | Contract | Behaviour |
| --- | --- | --- |
| POST `/booking-quotes` | HTTP-18, PP-08 | Quote and hold the rooms. `200` with PP's price and `expiresAt`. |
| POST `/booking-quotes/{quoteId}/release` | HTTP-31, PP-10 | The customer abandons a held quote before checkout. `202`. |
| POST `/bookings` | HTTP-19 | Create the order and start the PayPal checkout (pay-now, or escrow when Payment chooses it, M2-41). Needs `Idempotency-Key`. `202`. |
| GET `/bookings` | HTTP-20 | List the customer's accepted bookings and definitively rejected paid orders. |
| GET `/internal/v1/booking-quotes/{quoteId}?customerId=` | HTTP-28 (Payment only) | Stored quote total, currency, `holdStatus` and `expiresAt` for Payment. `404` for another customer. Not routed by the Gateway. |
| POST `/bookings/{bookingId}/cancellation` | HTTP-22, PP-05 | Ask PP to cancel an accepted booking (PP's `bookingId`). Needs `Idempotency-Key`. `202` with `cancellationStatus: REQUESTED` (M2-40). |
| GET `/internal/v1/booking-orders/{orderId}/binding?bookingId=` | PP-09 binding (Payment only, M2-40) | The accepted booking a PP-09 must match. `404 BINDING_NOT_FOUND` otherwise. Not routed by the Gateway. |
| GET `/internal/v1/booking-orders/{orderId}?customerId=` | HTTP-30 (Payment only, M2-31) | The order's `quoteId`, `status`, `closed`, quote `holdStatus` and `expiresAt`, `totalAmount` and `paymentProvider`, so Payment can start a new attempt; since M2-41 also `platformCode`, `providerId` and `checkIn` (additive). `404 ORDER_NOT_FOUND` for another customer. Not routed by the Gateway. |

## Shared PMS bookings (M2-43)

[Signed PMS v0.3.3](https://github.com/Sys-Arch-Des/Customer-Portal/blob/b7a4acfd0f4ff9a6744277dbc5389f877c7cf025/docs/contracts/RoomScanner-Shared-PMS-Contract-v0.3.3-signed.pdf)
§§4–7 govern these bookings. The wire version is `1.0`.

### HTTP-18 and booking identifiers

Omit `platformId` for a Team 13 room. The existing PP-08, PP-04, PP-06b, PP-10 and PP-05 routes
stay on Machine 4. For a Joint room, copy `room.platformId` and `room.entityId` from HTTP-17 into
`platformId` and `roomId` on the quote request. Only `platform-sq1-pp` and `platform-sq5-pp` are supported.

```json
{
  "quoteRequestId": "5fae851e-52a0-479c-8456-55903b30ffc7",
  "platformId": "platform-sq1-pp",
  "roomId": "example-room",
  "checkIn": "2027-01-10",
  "checkOut": "2027-01-12",
  "quantity": 1,
  "adults": 2,
  "children": 0
}
```

A rule refusal returns HTTP 422 with `error.code=BOOKING_RULE_VIOLATED`. The field error for
`ruleCode` contains the provider rule, such as `MIN_NIGHTS`. No hold or order is created.
Retry an uncertain quote with the same request ID and selection. A changed platform or selection
requires a fresh ID. Treat returned quote and reservation IDs as opaque CP references, including
on HTTP-19, HTTP-22 and HTTP-31. CP keeps the original PP references scoped by platform.

### Deployment and routing

Use the [Joint Compose override and read-only smoke check](../../infra/pms/README.md) on both backend hosts.

1. Run the [FX preflight from #169](https://github.com/Sys-Arch-Des/Customer-Portal/pull/169) before
   applying Payment V9. Apply Payment V10 (PMS cancellation) before Booking V7–V8 via Flyway.
   The internal refund endpoint accepts `PMS_CANCELLATION` for full refunds. The existing unique
   payment and PSP capture keys remain. If a disposable test database already ran the old PMS V9,
   use a fresh test database. Stop and investigate any shared history mismatch before deploying.
   Drain older Booking writers before V8. V8 backfills each reserved payment's reason from its
   linked requests and requires a reason on new reservations. Conflicting or missing reasons
   must be investigated if migration fails.
2. Mount the Joint CP client file and CA read-only outside Git on Search and Booking. Set
   `-Dcp.pms.client-file=/run/pms/platform-14.properties` on both services. Use `machine5:9096` with
   SASL_SSL, SCRAM-SHA-512 and hostname verification. A relative truststore path resolves next to
   the client file. Use a separate environment for fixtures. Never share a booking database across
   brokers. Without the option, partner quotes return 503 and local bookings remain available.
3. Booking replicas use group `platform-14.booking`. On `rs.pms.in.platform-14.*`, Booking writes
   requests and refund result events and reads replies. On `rs.pms.out.platform-14.*`, it reads
   PP refund requests and outcome events and writes refund acknowledgements. The Search consumer
   remains independent. No new topics are needed.
4. Confirm the platform grants and test T05–T10, T14 and T16 with the partner using sandbox money.
   Record IDs, versions and redacted results on #67. A local test run does not establish Joint acceptance.

### Recovery

Booking pins the route at quote time. A verified pay-now winner queues create with the stored
quote, even if a grant subsequently changes. Requests get eight seconds per attempt, three attempts
per correlation. A missing create decision starts lookup. An unknown decision stays unresolved.
Late cancellation and release replies can still settle the original call after retries stop.
Check the operator log for outstanding calls. An accepted snapshot supersedes an outstanding create
or lookup. Only a higher reservation version changes the stored state.

A definitive paid rejection starts compensation once. For `CAPTURE_ALREADY_USED`, investigate the
order and original PSP capture manually. Do not resubmit, issue a refund or change another reservation.
Compare Payment and the provider decision and record the resolution before taking financial action.

A cancellation refund must match the pinned provider, booking, owner, payment and full USD amount.
If the request arrives first, the reservation waits for the matching cancellation outcome. Payment
receives one stable operation key per winner. Each linked PP operation gets its own acknowledgement
and final result, with the same PSP reference. A pending or uncertain payment is retried under the
same key. Keep message and routing records for at least 14 days and while unsettled.

### Reconcile a conflicting PMS cancellation

An already known mismatch gets `PAYMENT_MISMATCH` before any reservation. If a newer snapshot
contradicts an acknowledged request, the worker or next valid alias records
`UNKNOWN_REQUIRES_RECONCILIATION` with `PAYMENT_MISMATCH`, logs the order and payment IDs
and stops retries. Replays and corrected IDs see that open state. No final result is emitted yet.

1. Match the alert to the order, PP, winning payment and linked IDs. Confirm the latest snapshot
   and cancellation reason with the PP. Check Payment and the original PSP capture for any
   completed or uncertain refund. Keep the hold while evidence is missing or contradictory.
2. Have the PP submit the corrected request with a new operation ID if necessary. Preserve all
   original requests. Never delete a reservation or generate a new payment key.
3. After verification, the database operator can use the following in Booking with bound parameters.
   Use the payment UUID, latest reservation version, linked operation ID matching the cancellation
   and a non-sensitive incident reference. There is no customer-facing override.

```sql
SELECT resume_pms_refund(:payment_id, :snapshot_version, :operation_id, :incident_ref);
```

A false result leaves the reservation unchanged. A true result resumes the same payment under
its original key. Verify one final result per linked ID with the same PSP reference. The function
is restricted to its owner and explicitly authorized operators. A completed stay without a
matching cancellation requires correction at the source before resumption.

### Request validation

A routable PMS refund request with an invalid envelope, including an unsupported major version,
gets a non-retryable `VALIDATION_ERROR` on the response topic with the same Kafka key, correlation
and attempt. This never reserves a refund. Invalid events and replies receive no response.

Run `mvn -pl booking-service,payment-service -am -Dtest=PmsBookingTests,CaptureModePolicyTests,PaymentFlowTests -Dsurefire.failIfNoSpecifiedTests=false test`
from `backend` with Docker running. Tests use disposable PostgreSQL and Kafka and a payment stub.

## HTTP-20 List own bookings

`GET /api/v1/bookings?limit=10` returns `data.items` newest first, with the CP
order ID as a tie breaker. Pass the opaque `data.nextCursor` back as `cursor`
until it is null. Page size defaults to 10 and accepts 1–50. Invalid syntax
returns 400. The page and cursor lookup both use the verified customer ID.

Each item contains `orderId`, `orderStatus`, `bookingId` (the PP reference),
`bookingStatus` (customer display), `reservationStatus` (PP value), `platformId`,
`providerId`, `providerName` (falls back to the ID), `checkIn`, `checkOut`,
`reviewEligibilityStatus`, `reviewEligibleFrom` and `group`. Rejected orders
have a null booking ID, display `REJECTED` and retain the compensation state in
`orderStatus`. Unpaid and unsettled orders have no entry.

For `PAYMENT_VERIFIED`, `BOOKING_SUBMISSION_PENDING` and `RECONCILIATION_REQUIRED`,
the payment return page in [M2-42](https://github.com/Sys-Arch-Des/Customer-Portal/pull/141)
reads HTTP-29 and uses its verified booking reference to fetch HTTP-21
(`GET /api/v1/bookings/{orderId}`). This shows payment and order progress
before PP decides. HTTP-20 does not put an undecided order in a review group.

Under CP §8.10, eligible approved or completed stays become `NOT_REVIEWED`
once the PP instant is reached and no active review exists. Otherwise pending
and approved stays before property-local checkout are `PENDING_AND_ACTIVE`.
All others are `PAST`. A missing or unreadable zone uses UTC+7 for that
VN/TH stay only. An unreadable zone logs a warning with the CP order ID.

### Review status for HTTP-20 (BE-U02)

Booking consumes [Rating events](../rating-service/README.md#active-reviews-for-booking)
on `rs.cp.rating.events`. The inbox drops redeliveries by message ID.
HTTP-20 checks `booking_active_review` locally by customer, platform and
PP booking ID. A higher version replaces the previous
state. An archive leaves an inactive row so delayed creations cannot undo it.
A new review of the same stay gets a higher version and becomes active again.
Booking still checks CP-01 eligibility independently.

Provision the CP-only topic on Machine 4, deploy Booking with migration V3.1
and start its consumer before upgrading Rating. Wait for both shard outboxes
and the Booking consumer lag to drain before checking the initial groups.
During delivery delays, a refresh can briefly show the previous group.
Rating still enforces ownership, eligibility and one active review per stay.

Apply V3.1 before the cancellation and payment status migrations (V4 and V5).
Check `flyway_schema_history` before rollout. If V4 or V5 is already applied
and V3.1 is missing, default Flyway validation stops startup with
`Detected resolved migration not applied to database`. Test a migration plan
for that database before deploying Booking.

Apply V4 and V5 before rolling out V6 (D28) to shared databases. V6 stores the locked
`fx_rate` and optional PayPal `fx_quote_id` on `booking_order` for PP-04.

## HTTP-18 · quote and hold

Request: `roomId`, `checkIn`, `checkOut`, `quantity`, `adults`, `children` (default 0) and an optional
`quoteRequestId` (UUID). Booking checks the fields and `quantity ≤ adults + children` before it contacts PP. `checkIn` must be today or
later in property time (UTC+7) and the stay at most 30 nights (D25); otherwise `422 VALIDATION_ERROR` on `checkIn` or
`checkOut` (M2-67). Then it
sends PP-08 on `rs.pp.booking.request` keyed by `quoteRequestId` with `platformId: platform-14` and the customer ID.
It waits for the reply through the shared request/reply client (first send plus three resends of 5 s, D1).

`quoteRequestId` is PP's idempotency key. Send the same ID and body again after a `503`: PP returns the same hold.
The same ID with another stay, or from another customer, returns `409 IDEMPOTENCY_CONFLICT` without a PP call.
A held or definitively rejected quote is answered from the database.

| PP outcome | HTTP-18 |
| --- | --- |
| Quote with `inventoryHoldStatus: HELD` and every echo matching the request | `200` |
| `ROOM_NOT_AVAILABLE` | `409 QUOTE_NOT_AVAILABLE` |
| `QUANTITY_EXCEEDS_GUESTS`, `GUESTS_EXCEED_CAPACITY` | `422` with the same code |
| `ROOM_NOT_FOUND` | `404 ROOM_NOT_FOUND` |
| `TEMPORARILY_UNAVAILABLE` or another retryable error | `503 QUOTE_TEMPORARILY_UNAVAILABLE`, `Retry-After: 10` |
| No reply to any attempt | `503 QUOTE_TEMPORARILY_UNAVAILABLE`; the quote is `UNKNOWN` until a retry settles it |
| A reply whose echo, amounts (`subtotal − discount = total`) or expiry do not match | `502 INVALID_PARTNER_RESPONSE` |

The response contains `quoteId`, `quoteRequestId`, the stay, `membership`, `discountPackageId`, `subtotalAmount`,
`discountAmount`, `totalAmount`, `expiresAt` and `holdStatus`. PP's `branchId` stays inside CP.

## HTTP-19 · order and checkout

Request: `quoteId`, `quoteRequestId`, `paymentProvider: PAYPAL` (contract §8.4). VNPAY was dropped on 19 Dec (D4).

1. Booking claims `(customer, CREATE_BOOKING, Idempotency-Key)` under a row lock together with the SHA-256 of the
   canonical request. The same key and body replay the stored response; another body returns
   `409 IDEMPOTENCY_CONFLICT`. Keys are 8–80 characters and replay for 24 hours.
2. The quote must belong to the customer, match `quoteRequestId`, be `HELD` with at least 30 s left and have no
   order yet. Otherwise `404 QUOTE_NOT_FOUND`, `409 QUOTE_MISMATCH`, `409 QUOTE_EXPIRED` or
   `409 QUOTE_ALREADY_ORDERED`. These refusals are stored and replayed.
3. D23: a USD total below USD 1.00 returns `422 AMOUNT_BELOW_MINIMUM` and Booking queues PP-10 with
   `ORDER_CLOSED_NO_PAYMENT`. A VND quote goes to Payment, which charges it in USD (D28, M2-71) and applies the
   minimum to the converted amount; Payment's `422` (`CURRENCY_NOT_SUPPORTED` for a currency it has no rate for,
   `AMOUNT_BELOW_MINIMUM`) closes the order and releases the hold the same way (step 6).
4. Booking commits the order in `PAYMENT_PENDING` with fulfilment route `SQUAD_PP` and the first status history
   row, then asks Payment for the first attempt (below).
5. Payment gave no usable answer (unreachable, timeout, `5xx`, a reply Booking cannot use, or an attempt Payment
   still reports as open): `503 PAYMENT_TEMPORARILY_UNAVAILABLE` with `Retry-After: 10`. Nothing is stored, so a
   retry with the same key resumes the order with the same payment `attemptKey`, and Payment returns the attempt it
   already created. A failed attempt alone never sends PP-10; Booking sends it only when it closes the order
   (step 6).
6. Payment definitively refused the attempt (`400`, `422`, `409 QUOTE_EXPIRED` or `409 PAYMENT_ATTEMPT_CLOSED`):
   no money can follow, so Booking closes the order (`closed_at`, `close_reason`), queues PP-10 with
   `ORDER_CLOSED_NO_PAYMENT` and stores the refusal for the key. A new key on that quote gets `409 QUOTE_EXPIRED`
   and the customer requests a new quote. `409 PAYMENT_ALREADY_SUCCEEDED` is returned but neither stored nor
   closed: the order is paid.

**Booking decision B1 (19 Dec, review of #121, to be confirmed by the PO):** a checkout that Payment refused to
open is closed for good. With PayPal as the only provider (D4) and no HTTP-30 retry yet, nothing can be paid on
that order, so it matches §8.9 "the CP order has been definitively closed with no payment attempt pending or
unknown". This is different from an attempt that opened and then failed (declined, cancelled on PayPal, expired):
that one does not close the order and does not send PP-10, and the customer may retry while the hold lasts.
HTTP-30 (M2-31, Payment) therefore answers a closed order (`closed_at` set) with `409 QUOTE_EXPIRED` and never
reopens it.

### Internal call to Payment Service (implemented in M2-19)

`POST {cp.booking.payment.base-url}/internal/v1/booking-payments` (Eureka `payment-service`, never routed by the
Gateway):

```json
{ "orderId": "…", "customerId": "…", "attemptKey": "booking-<orderId>-attempt-1", "purpose": "BOOKING",
  "paymentProvider": "PAYPAL", "amount": { "amount": 4500, "currency": "USD" }, "payBy": "2027-01-10T07:38:00Z",
  "platformCode": "platform-14", "providerId": "p-1", "checkIn": "2027-01-18" }
```

`platformCode`, `providerId` and `checkIn` (M2-41) come from the order and let Payment choose escrow
(payment-service README, "Escrow capture"). Payment treats a request without them as pay-now, and they are not part
of Payment's request hash, so a retry of a key stored before M2-41 still replays.

Payment answers `201` with `cpPaymentId`, `paymentProvider`, `paymentStatus` (`PAYER_ACTION_REQUIRED` or
`PAYMENT_PENDING`), an `https` `checkoutUrl` and `expiresAt`. The same `attemptKey` must return the same attempt.
A `4xx` is a definitive refusal and is replayed by the key. A `5xx`, timeout or connection error is retryable.

## HTTP-21 · view one order (M2-42)

`GET /api/v1/bookings/{orderId}` accepts the CP order UUID from HTTP-19 or the HTTP-29
`businessId` of a booking payment. The customer can check an order before PP creates a reservation.
An unknown order and an order owned by someone else both return `404 BOOKING_NOT_FOUND`.
The standard `data` envelope contains these fields.

| Fields | Source |
| --- | --- |
| `orderId`, `orderStatus`, `paymentId` | CP order and linked attempt. The link may be absent before checkout starts. Read HTTP-29 for verified attempt status. |
| `bookingId`, `reservationStatus` | PP reservation ID and snapshot, both nullable. Use the PP ID for HTTP-22. |
| `providerName`, `roomName`, `checkIn`, `checkOut`, `quantity`, `adults`, `children` | Stored stay details. Names are optional. |
| `cancellationStatus` | Latest cancellation request for this order and customer (`REQUESTED`, `ACCEPTED` or `REFUSED`). |
| `refusalCode` | Reason from that same request when refused (`BOOKING_NOT_CANCELLABLE`, `NOT_BOOKING_OWNER` or `BOOKING_NOT_FOUND`). Otherwise null. |
| `customerReturnStatus` | PP return payout mirror, independent of the cancellation decision. |

These fields are null until the M2-40 migration and the corresponding data are available.
HTTP-22 can replay the original `202 REQUESTED` for an existing key. Read HTTP-21 for
the latest decision, including a refusal that leaves the reservation status unchanged.

## PP-10 · release an unused hold

Sent only after explicit abandonment (`CUSTOMER_ABANDONED`) or a definitively closed checkout
(`ORDER_CLOSED_NO_PAYMENT`), never after a failed payment attempt (contract §8.9). Booking writes the
`partner_request` row and the PP-10 envelope to the cp-messaging outbox in one transaction. The relay publishes it
keyed by `quoteId`. Replies on `rs.pp.booking.response` are read by consumer group `rs.cp.booking`, deduplicated
through the inbox, and move the quote to `RELEASED`, `EXPIRED` or `CONVERTED`. A request without a reply is resent
with the same `correlationId` and payload every 5 s, four attempts in total, and then marked `FAILED`. PP's expiry
job still releases the hold at `expiresAt`.

A quote with an open order cannot be released here (`409 ORDER_IN_PROGRESS`): the customer may still retry the
payment on it with HTTP-30 until PP's expiry job releases the hold (D5a). After Payment refused the checkout the order is closed, and the route returns the hold status.

## PP-04 · paid booking, PP-06b, CP-01 and the one refund (M2-30)

Contract §8.5–§8.7, §8.11, §8.16; PP v0.6 §4.5–§4.11; CP-MONEY-S01, M01, M02.

1. **Winner → PP-04.** Payment's `payment.attempt.succeeded` (`rs.cp.payment.events`, M2-19) is checked against the
   order (customer, provider, amount, currency, `paymentStatus` `SUCCEEDED` or `CAPTURED_HELD`, capture ID). The
   status is stored in `booking_order.payment_status` (V5). In one transaction with the inbox row the
   order moves `PAYMENT_PENDING → PAYMENT_VERIFIED → BOOKING_SUBMISSION_PENDING` and one PP-04 is queued
   (`partner_request` CREATE_BOOKING, `PENDING`). A second event for the order changes nothing. Payment publishes one winner per order and refunds any later
   success itself (M2-31), and a closed order never had a PayPal order, so neither reaches Booking.
2. **Submission.** The submitter reads the customer's current email from Identity
   (`GET /internal/v1/customers/{id}/contact`, outside any lock; an outage waits `identity-retry`), then sends
   `booking.create.request` through the outbox keyed by `orderId` with `idempotencyKey booking-<orderId>-v1`.
   `totalAmount` and `baseAmount` are the quote; `gatewayAmount`, `fxRate` and `fxQuoteId` are what Payment
   captured and locked (D28: a VND quote has the USD capture and its rate, a USD quote has `null` rate and ID).
   `customerName` is `null` (CP collects no name; PP v0.6 §4.5 allows it), `baseAmount` is the quoted total.
   `paymentStatus` is Payment's status of the winner (contract §8.5 R7): `SUCCEEDED` for pay-now, `CAPTURED_HELD`
   for an escrow capture (M2-41, ESCROW.md rule 1). An order verified before V5 has no stored status and was
   pay-now, so it sends `SUCCEEDED`.
   The stored payload is resent unchanged, with the same correlationId (D1: 1 + 3 sends, 5 s).
3. **Decision.** `ACCEPTED` adopts the reservation (`BOOKING_ACCEPTED`, quote `CONVERTED`). A stored rejection code
   (`QUOTE_NOT_FOUND`, `QUOTE_EXPIRED`, `QUOTE_MISMATCH`, `QUOTE_ALREADY_USED`, `PAYMENT_MISMATCH`,
   `CAPTURE_ALREADY_USED`, `ROOM_NOT_FOUND`) moves to `BOOKING_REJECTED → COMPENSATION_PENDING`. A retryable envelope
   error waits for the resend; any other envelope error, another code or no reply after every send is
   `RECONCILIATION_REQUIRED`.
4. **Reconciliation.** PP-06b `booking.lookup.request` (`platformId`, `customerId`, `orderId`) with backoff from
   `reconcile-backoff` to `reconcile-max`. `UNKNOWN` resends the same PP-04, which replays a stored decision or is
   decided now. `UNKNOWN` or a timeout never refunds.
5. **CP-01.** `booking.outcome.changed` on `rs.pp.booking.outcome`, the PP-04 accepted reply and the PP-06b
   `BookingSummary` go through one rule: applied only when `reservationVersion` is newer than
   `last_pp_outcome_version`, and only if platform, customer, provider, branch and `bookingId` match. A first CP-01
   also settles an order still waiting for its PP-04 reply. In the same transaction Booking writes, on
   `rs.cp.booking.events` keyed by PP's `bookingId`:
   - `booking.status.changed` (§8.16) when the customer-facing status becomes `CONFIRMED` (PP `APPROVED`) or
     `CANCELLED` (`CANCELLED_BY_*`); no contact data;
   - `booking.review.eligibility.changed` for every applied snapshot, which Rating stores in `review_eligibility`.
6. **One refund.** `refund-<orderId>-v1` to Payment `POST /internal/v1/booking-payments/{paymentId}/refunds`, full
   captured amount. `PENDING` or no answer retries with the same operation and backoff; `SUCCEEDED` →
   `COMPENSATED`, `FAILED` → `COMPENSATION_FAILED` with Payment's `failureCode`.

D26: `provider_name` and `room_name` are stored from the PP-08 reply when PP sends them and copied to the order; the
status event carries `providerName: null` until then.

## HTTP-22 / PP-05 · customer cancellation (M2-40)

Contract §8.13, §8.10, §8.16, D1, D18; PP v0.6 §4.7, §4.10, §4.11; CP-MONEY-M02, CP-MONEY-U03. The pages are M2-42/43
(Figma "Cancellation · Confirm request / Request sent / Return pending / Return received", 128:1044–128:1181).

1. **Request.** `POST /api/v1/bookings/{bookingId}/cancellation`, `bookingId` is PP's reservation ID, optional body
   `{ "reason": "…" }` (at most 500 characters, blank = none). `Idempotency-Key` follows HTTP-19 (8–80 characters,
   SHA-256 of `bookingId` and `reason`, 24 h replay; another body is `409 IDEMPOTENCY_CONFLICT`).
2. **Checks.** The signed-in customer's order must be `BOOKING_ACCEPTED` with that `bookingId`, otherwise
   `404 BOOKING_NOT_FOUND` (also for another customer's booking). A reservation that is not `PENDING` or `APPROVED`
   is `409 BOOKING_NOT_CANCELLABLE`. Both refusals are stored and replayed for the key. Cutoff and refund rules are
   PP's decision (D18).
3. **One open request.** Booking stores a `booking_cancellation` (`REQUESTED`). A second key while one is open
   returns the same `cancellationId`; nothing new is sent.
4. **PP-05.** In the same transaction the `partner_request` (`CANCEL_BOOKING`) and `booking.cancel.request` go to
   the outbox, keyed by `bookingId`: `{ cancellationId, platformId, bookingId, customerId, reason }`. PP deduplicates
   on `(platformId, cancellationId)` (PP v0.6 §4.7), so there is no separate `idempotencyKey`.
5. **Answer:** `202 {"data":{"bookingId","cancellationId","cancellationStatus":"REQUESTED","reservationStatus"}}`,
   `reservationStatus` still `PENDING` or `APPROVED` ("Cancellation request sent", reservation still Confirmed).

| PP-05 outcome | Booking |
| --- | --- |
| `data` with `bookingStatus: CANCELLED_BY_CUSTOMER` | Snapshot and payment mirror applied by the version rule (below); cancellation `ACCEPTED`; `booking.status.changed CANCELLED` with `returnStatus` (usually `PENDING`) |
| `BOOKING_NOT_CANCELLABLE`, `NOT_BOOKING_OWNER`, `BOOKING_NOT_FOUND` | Cancellation `REFUSED` with that `refusal_code`; reservation unchanged. A new key may ask again. |
| `TEMPORARILY_UNAVAILABLE` or `retryable` | Stays `REQUESTED`; the resend job asks again |
| `IDEMPOTENCY_CONFLICT`, `VALIDATION_ERROR`, another code, an unusable reply | Not a decision: stays `REQUESTED` and is asked again later with backoff |
| No reply | Resent with the same correlationId and payload, `resend-after` apart, D1's `max-attempts` sends, then later rounds with a doubling wait (`backoff` → `max-backoff`). Never given up, never a new `cancellationId` (D1: silence never cancels twice). |
| CP-01 `CANCELLED_BY_CUSTOMER` first | Settles the open cancellation as `ACCEPTED` and stops the resends; the late PP-05 reply changes nothing |

A provider cancellation (`CANCELLED_BY_PROVIDER` on CP-01) needs no request here. It produces the same `CANCELLED`
event; an open customer request stays `REQUESTED` until PP answers it.

## Payment mirror and `returnStatus` (M2-40)

Every snapshot (PP-04 accepted reply, PP-06b, PP-05 reply, CP-01) may carry PP's `payment` mirror (PP v0.6 §4.5).
Booking stores `pp_payment_status`, `return_payout_status`, `return_payout_reference` and `refund_reference` with the
snapshot, so only a newer `reservationVersion` changes them. A mirror whose `cpPaymentId` is not the order's winner
is ignored and logged; an unknown `returnPayoutStatus` is stored as null.

`booking.status.changed` (§8.16) has a new optional field `returnStatus`: the `RETURN_PAYOUT` status when PP asked
for one (`PENDING`, `SUCCEEDED`, `FAILED`, `UNSUPPORTED`, `UNKNOWN_REQUIRES_RECONCILIATION`), else the refund of the
capture from the transaction status (`REFUND_PENDING` → `PENDING`, `REFUNDED` → `SUCCEEDED`, `REFUND_FAILED` →
`FAILED`, escrow), else `NOT_REQUIRED`, or null while PP has sent no mirror. Booking publishes the event when the
customer-facing status becomes `CONFIRMED` or `CANCELLED` (as before) and again for a `CANCELLED` booking whenever
`returnStatus` changes (status stays `CANCELLED`, higher `reservationVersion`, PP v0.6 §4.11 "CP-05 return result").
This covers customer and provider cancellations. Still no contact data.

## Internal binding for Payment (M2-40)

`GET /internal/v1/booking-orders/{orderId}/binding?bookingId={bookingId}` (Eureka only). Payment checks every PP-09
against it before any PSP call (contract §8.8, R4).

```json
{ "orderId": "…", "bookingId": "res-1", "customerId": "<uuid>", "platformId": "platform-14", "providerId": "p-1",
  "cpPaymentId": "<uuid>", "paymentProvider": "PAYPAL", "totalAmount": { "amount": 4500, "currency": "USD" },
  "reservationStatus": "CANCELLED_BY_CUSTOMER", "orderStatus": "BOOKING_ACCEPTED" }
```

`200` only when the order is `BOOKING_ACCEPTED` with that PP `bookingId` and a winning payment. `platformId` is
`booking_order.platform_code` (the platform code the booking was made with), `cpPaymentId` the winner from
`payment.attempt.succeeded`. Anything else (unknown or malformed order ID, missing or other `bookingId`, order not
accepted) is `404 {"error":{"code":"BINDING_NOT_FOUND",…}}`.

## Physical data model (`booking_db`, Flyway V2, V3, V3.1, V4, V5)

| Table | Purpose |
| --- | --- |
| `booking_quote` | One row per `quoteRequestId`: customer, request hash, stay, status and PP's held quote |
| `booking_order` | ERD order with quote snapshot, `fulfilment_route`, `payment_id` and order status CHECK of §8.10 |
| `booking_active_review` | V3.1 · Latest `active` flag and event `version` per primary key `(customer_id, platform_id, booking_id)`. Inactive rows prevent an older create event from restoring an archived review. |
| `booking_status_history` | Every order status change; unique `(source_channel, source_message_id)` for PP events |
| `idempotency_record` | HTTP-19 key, request hash, order and replayable response |
| `partner_request` | Every PP-08, PP-10, PP-04, PP-06b and PP-05 request, its attempts, last error and reply time |
| `booking_cancellation` | HTTP-22 requests (V4): `cancellation_id`, order, PP `bookingId`, customer, `reason`, `REQUESTED`/`ACCEPTED`/`REFUSED`, `refusal_code` |

V3 (M2-30) adds to `booking_order` the winning payment (`payment_capture_reference`, `payment_merchant_reference`,
`gateway_amount_minor`, `gateway_currency`, `paid_at`), the reservation snapshot (`pp_review_eligibility`,
`pp_review_eligible_from`, `pp_property_time_zone`), reconciliation (`reconcile_next_at`, `reconcile_attempts`), the
refund (`rejection_code`, `compensation_operation_id`, `compensation_reference`, `compensation_failure`,
`compensation_next_at`, `compensation_attempts`) and D26 names on quote and order.

V4 (M2-40) adds `booking_cancellation` (partial unique index: one `REQUESTED` per order),
`partner_request.cancellation_id`, and on `booking_order` the payment mirror `pp_payment_status`,
`return_payout_status` (CHECK of PP's operation statuses plus `NOT_REQUIRED`), `return_payout_reference`,
`refund_reference` and `payment_mirror_at`.

V5 (M2-41) adds `booking_order.payment_status` (CHECK `SUCCEEDED` or `CAPTURED_HELD`): the status of the verified
winner that PP-04 sends. `pp_payment_status` stays PP's mirror. For the M2-26 ERD update: a new column on
`booking_order`.

Differences from the ERD page "CP · Booking", to be applied with M2-26 (M2-40 adds the new `booking_cancellation` table,
`partner_request.cancellation_id` and the payment mirror columns above): the new `booking_quote` table (the ERD keeps
quote fields only on the order), `partner_request.quote_request_id` (quote requests precede the order),
`booking_order.subtotal_minor` instead of `unit_price_minor` (PP-08 returns totals only) and platform codes as
`varchar(32)` (`platform-14` does not fit `VARCHAR(10)`), and `booking_order.closed_at` / `close_reason` for a checkout
Payment refused (§8.10 has no closed status, so the order stays `PAYMENT_PENDING`). Display snapshots and lead-guest fields join PP-04 (M2-30).

`OrderStatus` encodes the allowed moves of contract §8.10. For example, `RECONCILIATION_REQUIRED` can never move to
compensation, because an unknown PP-04 outcome is never refunded.

## Configuration

| Property | Default | Notes |
| --- | --- | --- |
| `spring.kafka.consumer.group-id` | `rs.cp.booking` | Machine 4 grants CP groups by the `rs.cp.` prefix |
| `cp.messaging.reply-consumer-group` | `rs.cp.booking.replies.<INSTANCE>` | One group per instance for PP-08 replies |
| `cp.booking.platform-id` | `platform-14` | `CP_PLATFORM_ID` |
| `cp.booking.payment.base-url` | `http://payment-service` | `PAYMENT_SERVICE_URL`; resolved through Eureka |
| `cp.booking.release.resend-after` / `max-attempts` | `5s` / `4` | PP-10 resend policy |
| `cp.booking.submission.resend-after` / `max-attempts` | `5s` / `4` | PP-04 and PP-06b resend policy (D1) |
| `cp.booking.submission.reconcile-backoff` / `reconcile-max` | `10s` / `5m` | PP-06b rounds, doubling |
| `cp.booking.submission.identity-retry` | `10s` | Wait after Identity gave no email |
| `cp.booking.compensation.backoff` / `max-backoff` / `lease` | `10s` / `5m` / `1m` | Refund retries |
| `cp.booking.identity.base-url` | `http://identity-service` | Resolved through Eureka |
| `cp.booking.cancellation.resend-after` / `max-attempts` | `5s` / `4` | PP-05 D1 resends |
| `cp.booking.cancellation.backoff` / `max-backoff` | `30s` / `10m` | Later PP-05 rounds, doubling |

## Verification

Run `mvn -B -pl booking-service -am verify` from `backend` with JDK 21 and Docker. `BookingFlowTests` starts
PostgreSQL (with `infra/postgres/init-shared.sh`) and Kafka 4.1.1 containers. A listener plays PP Booking on
`rs.pp.booking.request`, and a local HTTP server plays the Payment endpoint. `PaidBookingFlowTests` (M2-30) adds
Payment's winner event, PP-04/PP-06b answers, CP-01 events and local Payment (checkout, refunds) and Identity stubs.
`CancellationFlowTests` (M2-40) adds PP-05 answers (accepted, refused, `IDEMPOTENCY_CONFLICT`, silent), CP-01
cancellations with the payment mirror, the `returnStatus` events and the binding endpoint.
