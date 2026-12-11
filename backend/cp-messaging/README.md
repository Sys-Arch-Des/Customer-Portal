# cp-messaging

Shared Kafka library for every CP service (M2-06). It implements CP contract §1.3 and §3 and decision D1.
Add the dependency and Spring Boot configures it; there is nothing to copy into a service.

| Piece | Class | What it guarantees |
|---|---|---|
| Envelope | `KafkaEnvelope`, `EnvelopeCodec` | `messageId`, `correlationId`, `type`, `timestamp` (UTC ISO 8601), `attempt`, `payload`. Replies carry `{"data": …}` or `{"error": …}`, never both. |
| Operation index | `KafkaOperations` | Every request has a request topic and a reply topic (`KafkaOperation`). CP-01 and CP-05 are one-way `KafkaEvent`s. |
| Request/reply | `RequestReplyClient` | Replies are matched by `correlationId`. The first send is followed by up to 3 resends at 5 s each, with the same `correlationId`, record key and payload. No reply means `RequestOutcome.Unknown`, never a rejection. |
| Outbox | `OutboxWriter`, `OutboxRelay` | The message is written in the business transaction and published after commit, at least once, with its original `messageId`. |
| Inbox | `InboxDeduplicator` | A handler runs once per `messageId` and consumer. Its changes and the inbox row commit together. |

## Use it in a service

```yaml
spring:
  flyway:
    locations: classpath:db/migration,classpath:db/messaging   # outbox_event + inbox_message (V1.0.1)
cp:
  messaging:
    reply-topics: [rs.pp.booking.response]   # reply topics of the requests this service sends
```

### Send a request (CP → PP)

```java
RequestOutcome<QuoteData> outcome = client
        .request(KafkaOperations.PP_08_QUOTE, quoteRequestId, new QuoteRequest(...), QuoteData.class)
        .join();                                   // at most 4 × 5 s

switch (outcome) {
    case RequestOutcome.Success<QuoteData> s -> show(s.data());
    case RequestOutcome.ErrorReply<QuoteData> e -> reject(e.error());           // definitive answer from PP
    case RequestOutcome.Unknown<QuoteData> u -> keepPendingAndReconcile(u.correlationId());  // never reject
}
```

- The record key is the business ID (`orderId`, `quoteRequestId`, ...), so every attempt goes to the same partition.
- To resume a request after a restart (for example a PP-04 that is still `BOOKING_SUBMISSION_PENDING`), pass the
  stored `correlationId` to the second `request(...)` overload.
- Each instance reads its reply topics in its own consumer group, from the latest offset, and keeps only the
  replies it waits for. A reply that arrives while nobody waits is dropped; the request ends `Unknown` and is
  reconciled (for PP-04, with PP-06b).

### Publish an event or a reply that must not be lost (outbox)

```java
@Transactional
public void finishOperation(PaymentOperation op) {
    operations.save(op.succeeded());
    outbox.enqueue(KafkaOperations.CP_05_PAYMENT_OPERATION_RESULT.topic(), op.bookingId(),
            KafkaEnvelope.event("payment.operation.result", op.correlationId(), result(op)));
}
```

`enqueue` throws if no transaction is active. The relay polls every 500 ms, claims rows with
`FOR UPDATE SKIP LOCKED` (safe with several instances) and stops a batch at the first failure so later rows do not
overtake it. For a read-only reply (CP-02, CP-03, CP-04) send directly with `EnvelopeSender`.

### Consume a message once (inbox)

```java
@KafkaListener(topics = "rs.pp.booking.outcome", groupId = "booking-service")
void onOutcome(String json) {
    KafkaEnvelope<JsonNode> envelope = codec.decode(json);
    inbox.processOnce("booking-service.cp-01", envelope, () -> bookings.apply(envelope));
}
```

The inbox drops a redelivered message (same `messageId`). An intentional resend has a **new** `messageId`, so
handlers must still be idempotent on the business ID, as the contract requires.

## Settings (`cp.messaging.*`)

| Property | Default | Notes |
|---|---|---|
| `reply-topics` | empty | No reply listener when empty. |
| `reply-consumer-group` | `<app>.replies.<random>` | One group per instance. |
| `retry.max-resends` | `3` | D1. |
| `retry.reply-timeout` | `5s` | D1. |
| `outbox.relay-enabled` | `true` | |
| `outbox.poll-interval` | `500ms` | |
| `outbox.batch-size` | `100` | |
| `outbox.send-timeout` | `10s` | Broker acknowledgement per row. |

Published outbox rows and old inbox rows are kept for now. A retention job is part of the deployment hardening.
