# Customer Portal backend · M2-57

Choose the column that matches the code under review. These are logical C4 views, independent of deployment status and replica counts.

| View | [Main at fcc8def](https://github.com/Sys-Arch-Des/Customer-Portal/tree/fcc8def/backend) | [Kafka migration at 6933552](https://github.com/Sys-Arch-Des/Customer-Portal/tree/6933552/backend) |
| --- | --- | --- |
| Containers | [Backend](containers.svg) | [Backend after #145](kafka/containers.svg) |
| Components | [Booking](booking.svg) | [Booking after #145](kafka/booking.svg) |
| Components | [Payment](payment.svg) | [Payment after #145](kafka/payment.svg) |

Blue boxes represent CP services or components, green boxes represent storage, purple marks Machine 4 and grey marks external dependencies. Follow calls from caller to owner and events from source to consumer. Database polling arrows follow the records. PostgreSQL groups service-owned stores for readability. Each service accesses its own tables.

## Containers

![Backend dependencies on main](containers.svg)

The [Gateway](../../backend/api-gateway) resolves services through Eureka. Notification checks Redis for revoked WebSocket sessions. Team 13 traffic uses Machine 4. [Search](../../backend/search-catalogue-service) can also query Machine 5 for shared inventory and room details when configured. Neither column assumes the proposed PMS booking adapter in #171.

Dashed arrows identify the seven calls changed by [#145](https://github.com/Sys-Arch-Des/Customer-Portal/pull/145). Labels name operations. Main uses internal HTTP. The migration routes each call and its correlated reply through Machine 4 using [cp-messaging](../../backend/cp-messaging). The two contact callers share one pair. Each operation uses the prefix `rs.cp.` and suffixes `.request` and `.response`.

| Caller | Owner | Operations |
| --- | --- | --- |
| Booking and Notification | Identity | `identity.contact` |
| Payment | Booking | `booking.quote`, `booking.order`, `booking.binding` |
| Booking | Payment | `payment.checkout`, `payment.refund` |

[Membership](../../backend/membership-event-service) already requests Premium checkout over Kafka using `purposeRefId`. After #145 the same Payment listener dispatches booking requests by purpose, using `orderId` for `BOOKING`. Customer HTTP routes remain at the Gateway.

## Booking

![Booking lifecycle on main](booking.svg)

[Booking](../../backend/booking-service) acquires a quote and hold through PP-08. PP-10 releases an unused hold. OrderService claims the idempotency key before checkout. A winning payment starts PP-04. If the reply is missing, PaidBookingService reconciles by order ID through PP-06b. A rejection records a stable compensation ID before the worker requests a refund. CancellationService handles HTTP-22 and the PP-05 decision. ReservationSnapshots applies newer versions, while review events update the stay list locally.

## Payment

![Payment lifecycle on main](payment.svg)

[Payment](../../backend/payment-service) owns provider calls. Under D28, FxRates checks PayPal, Vietcombank and the configured fallback for VND quotes. Checkout locks the USD charge and rate for the attempt. HTTP-30 reconciles an unknown attempt before trying again. Callback, webhook and scheduled reconciliation converge on one winner. Late captures enter refund processing.

For PP-09, Payment checks the accepted booking binding before moving funds. The operation ledger tracks retries and the outbox emits CP-05 results. Escrow release, capture refund and a provider-funded return payout are distinct operations. A generic `PAYOUT` is unsupported. Releasing an inventory hold through PP-10 belongs to Booking.

## Refresh

Run `python3 docs/c4/render.py` with Graphviz `dot` installed. Update the revision labels and source links together. Inspect both columns at full size, compare each listener and owner against its branch, then commit the source and generated SVGs together. Once #145 lands, promote the Kafka views to the baseline after checking the merge commit.

See also the [frontend diagrams](frontend/README.md).
