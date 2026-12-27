# Customer Portal backend · M2-57

These three views describe [main at a1031f1](https://github.com/Sys-Arch-Des/Customer-Portal/tree/a1031f1/backend).
They show logical responsibilities. Machine placement and replica counts belong to the deployment plan.

Blue boxes are CP applications or components, green boxes are storage, purple is Kafka and grey boxes are outside the backend. Follow a caller to its dependency. For event delivery and outbox polling, follow the record from its source to the reader. PostgreSQL groups independent databases for readability. Services do not join each other's tables.

## 1 · Containers

![Backend containers and communication paths](containers.svg)

Notification checks Redis for revoked STOMP sessions on connect and while connected. The gateway resolves service instances through Eureka. Internal HTTP edges here describe the baseline. Provider traffic uses the broker. Only Payment talks to PayPal. The membership scaffold is included to distinguish a configured route from a finished workflow.

## 2 · Booking

![Booking order, hold and reconciliation paths](booking.svg)

[Booking](../../backend/booking-service) owns the order. Follow the quote into a claimed order and checkout. A successful payment starts the provider confirmation flow. A missing reply leaves the outcome open for lookup. On rejection, PaidBookingService stores the compensation operation ID before a scheduled worker claims the record. The worker reuses this ID across restarts and records the refund outcome. Review events update a local projection used by the stay list.

## 3 · Payment

![Payment checkout, callbacks and single-winner settlement](payment.svg)

[Payment](../../backend/payment-service) owns attempts and refunds. Browser callbacks, verified webhooks and reconciliation can race. They converge on settlement, which chooses a winner before the outbox publishes success. For a second capture, ReconciliationSweep reads dueLate refunds and invokes RefundService directly. Booking does not need to send another request.

## Refresh before the integrated rehearsal

| Pending change | Update after it lands |
| --- | --- |
| #138, #139, #143 | Add cancellation, PP-09 binding and operation ledger, CP-05 results, authorization, capture, hold and release. Distinguish release from bank payout. |
| #145 | Replace internal HTTP arrows with six Kafka request/reply pairs including binding. Keep customer HTTP and PayPal HTTPS. |
| #59 | Verify the membership checkout dispatcher and notification event consumer against the integrated code. |

Run `python3 docs/c4/render.py` with Graphviz on PATH after editing the source. Update the baseline in the renderer and here together. Review the rendered labels and compare each route and listener against its service before publishing.
