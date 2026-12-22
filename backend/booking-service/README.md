# Booking core (M2-20)

The Gateway forwards these routes to Booking on port 8005. All of them need a signed-in customer: Booking trusts
the verified `X-User-Id` and `X-User-Role` headers that the Gateway injects (M2-18). Keep port 8005 private.

| Route under `/api/v1` | Contract | Behaviour |
| --- | --- | --- |
| POST `/booking-quotes` | HTTP-18, PP-08 | Quote and hold the rooms. `200` with PP's price and `expiresAt`. |
| POST `/booking-quotes/{quoteId}/release` | HTTP-31, PP-10 | The customer abandons a held quote before checkout. `202`. |
| POST `/bookings` | HTTP-19 | Create the order and start the PayPal pay-now checkout. Needs `Idempotency-Key`. `202`. |
| GET `/internal/v1/booking-quotes/{quoteId}?customerId=` | HTTP-28 (Payment only) | Stored quote total, currency, `holdStatus` and `expiresAt` for Payment. `404` for another customer. Not routed by the Gateway. |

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
3. D23: a non-USD quote returns `422 CURRENCY_NOT_SUPPORTED`, and a total below USD 1.00 returns
   `422 AMOUNT_BELOW_MINIMUM`. In both cases Booking queues PP-10 with `ORDER_CLOSED_NO_PAYMENT`.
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
M2-31 must therefore answer HTTP-30 on a closed order (`closed_at` set) with `409 QUOTE_EXPIRED` and never
reopen it.

### Internal call to Payment Service (implemented in M2-19)

`POST {cp.booking.payment.base-url}/internal/v1/booking-payments` (Eureka `payment-service`, never routed by the
Gateway):

```json
{ "orderId": "…", "customerId": "…", "attemptKey": "booking-<orderId>-attempt-1", "purpose": "BOOKING",
  "paymentProvider": "PAYPAL", "amount": { "amount": 4500, "currency": "USD" }, "payBy": "2027-01-10T07:38:00Z" }
```

Payment answers `201` with `cpPaymentId`, `paymentProvider`, `paymentStatus` (`PAYER_ACTION_REQUIRED` or
`PAYMENT_PENDING`), an `https` `checkoutUrl` and `expiresAt`. The same `attemptKey` must return the same attempt.
A `4xx` is a definitive refusal and is replayed by the key. A `5xx`, timeout or connection error is retryable.

## PP-10 · release an unused hold

Sent only after explicit abandonment (`CUSTOMER_ABANDONED`) or a definitively closed checkout
(`ORDER_CLOSED_NO_PAYMENT`), never after a failed payment attempt (contract §8.9). Booking writes the
`partner_request` row and the PP-10 envelope to the cp-messaging outbox in one transaction. The relay publishes it
keyed by `quoteId`. Replies on `rs.pp.booking.response` are read by consumer group `rs.cp.booking`, deduplicated
through the inbox, and move the quote to `RELEASED`, `EXPIRED` or `CONVERTED`. A request without a reply is resent
with the same `correlationId` and payload every 5 s, four attempts in total, and then marked `FAILED`. PP's expiry
job still releases the hold at `expiresAt`.

A quote with an open order cannot be released here (`409 ORDER_IN_PROGRESS`): closing an order depends on its
payment attempts (M2-31). After Payment refused the checkout the order is closed, and the route returns the hold status.

## Physical data model (`booking_db`, Flyway V2)

| Table | Purpose |
| --- | --- |
| `booking_quote` | One row per `quoteRequestId`: customer, request hash, stay, status and PP's held quote |
| `booking_order` | ERD order with quote snapshot, `fulfilment_route`, `payment_id` and order status CHECK of §8.10 |
| `booking_status_history` | Every order status change; unique `(source_channel, source_message_id)` for PP events |
| `idempotency_record` | HTTP-19 key, request hash, order and replayable response |
| `partner_request` | Every PP-08 and PP-10 request, its attempts, last error and reply time |

Differences from the ERD page "CP · Booking", to be applied with M2-26: the new `booking_quote` table (the ERD keeps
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

## Verification

Run `mvn -B -pl booking-service -am verify` from `backend` with JDK 21 and Docker. `BookingFlowTests` starts
PostgreSQL (with `infra/postgres/init-shared.sh`) and Kafka 4.1.1 containers. A listener plays PP Booking on
`rs.pp.booking.request`, and a local HTTP server plays the Payment endpoint.
