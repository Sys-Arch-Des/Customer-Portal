# Sprint 3 rehearsal pack

These are proposed steps. No run, speaker agreement or sign-off is implied.
All dates are Vietnam time. Dinh maintains the run record. Tri reviews #75 and #78.

## #84 · Interview and proposed demo order

| Time | Proposed speaker | Show and explain |
| --- | --- | --- |
| 0–2 min | Dinh | Trace the SPA through Caddy, Gateway and discovery. Identify the trust boundary between CP topics and partner operations. |
| 2–5 min | Tri | Register and activate a regional account, log in, upgrade to Premium, demonstrate favourite events, expiry and notification delivery. Explain the shard choice and retry behaviour. |
| 5–7 min | Long | Search, choose a room, obtain a quote, explain the SPA and identify the owning platform. |
| 7–12 min | Dinh | Checkout, retry a declined attempt, show booking groups, reconcile a lost reply, then cancel a separate booking and trace its refund. Use the [escrow cases](escrow.md) for hold and release. |
| 12–15 min | Long | Post and archive a review, show rating failover evidence and trace one cross-squad PMS booking. |
| 15–17 min | Dinh | Show one isolated failure, recovery and the rollback decision. Reserve time for individual questions. |

### Dinh's interview prompts

- **Why separate a hold, order and attempt?** The quote fixes an amount until its expiry. The order owns the stay. Payment can replace a failed attempt while preserving the order. Contrast a retry with replaying the same idempotency key. Demonstrate the IDs in HTTP-19, HTTP-29 and HTTP-30.
- **What if two PSP results succeed?** Trace PaymentAttemptService and SettlementService. Reconcile an uncertain attempt before opening another. Lock the winner decision, publish the committed winner via the outbox and follow compensation for any extra capture. The trade-off is delayed resolution and operational work for stuck refunds.
- **Why avoid a refund on timeout?** PP may have accepted PP-04. Show PaidBookingService and the lookup in PaidBookingFlowTests.aLostReplyIsReconciledByLookupAndTheSamePp04NeverRefunds. Contrast aDefinitiveRejectionIsRefundedOnceWithOneOperation. Explain why a late CP-01 cannot overwrite newer state.
- **What does Kafka cost?** The gateway authenticates customer requests and discovers instances. Kafka carries partner operations and events. With #145 it also carries internal lookups. Correlation joins replies to requests. Bounded waits protect callers but leave outcomes uncertain. Business keys protect retries, and inbox/outbox processing tolerates redelivery. Show one correlation ID and one stable business ID.
- **What does escrow guarantee?** Distinguish authorization, capture held by the platform and transfer to a registered provider. Trace one PP-09 to CP-05. Explain the exposure of a platform-funded refund after release and identify any unresolved partner decision.

Use [Booking](../../backend/booking-service), [Payment](../../backend/payment-service) and the C4 views in #146. State the demo SHA before explaining any feature on an unmerged branch.

### Sign-off record

Each speaker should explain one trade-off and recover from one failure without prompts. Record actual order, date, speaker acknowledgements, question missed, owner and retest link on #84. Dinh verifies the agreed sequence after Tri and Long confirm.

- [ ] Dinh · platform, Booking and Payment
- [ ] Tri · Identity, Membership and Notification
- [ ] Long · SPA, Search, Rating and PMS

See [deployment and rollback](deployment.md) for the two full rehearsals.
