# cp-messaging

Shared Kafka library for every CP service (M2-06). It implements CP contract §1.3 and §3 and decision D1.
Add the dependency and Spring Boot configures it; there is nothing to copy into a service.

| Piece | Class | What it guarantees |
|---|---|---|
| Envelope | `KafkaEnvelope`, `EnvelopeCodec` | `messageId`, `correlationId`, `type`, `timestamp` (UTC ISO 8601), `attempt`, `payload`. Replies carry `{"data": …}` or `{"error": …}`, never both. |
| Operation index | `KafkaOperations` | Every request has a request topic and a reply topic (`KafkaOperation`). CP-01 and CP-05 are one-way `KafkaEvent`s. |
| Request/reply | `RequestReplyClient` | Replies must match both `correlationId` and the operation’s `replyType`. The first send is followed by up to 3 resends at 5 s each, with the same `correlationId`, record key and payload. No reply, or shutdown while waiting, means `RequestOutcome.Unknown`, never a rejection. |
| Outbox | `OutboxWriter`, `OutboxRelay` | The message is written in the business transaction and published after commit, at least once, with its original `messageId`, in order per record key. |
| Inbox | `InboxDeduplicator` | A handler runs once per `messageId` and consumer. Its changes and the inbox row commit together. |

## Use it in a service

```yaml
cp:
  messaging:
    reply-topics: [rs.pp.booking.response]   # reply topics of the requests this service sends
```

Nothing else is needed. In a service with a database and Flyway, the library creates `outbox_event` and
`inbox_message` from `classpath:db/messaging` with its **own** history table,
`flyway_schema_history_cp_messaging`, after the service's own migrations. Library versions therefore never mix
with the service's V1, V2 ... The library uses its own String/String Kafka clients built from `spring.kafka.*`
(broker, SASL, SSL), so a service may configure other serializers for its own messages.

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
  reconciled (for PP-04, with PP-06b). A reply whose payload has neither or both of `data` and `error` is ignored.
- At startup the first send waits until the reply listener has its partitions and has fixed its position
  (`ReplyListener.ready()`, at most `retry.ready-timeout`, 10 s). A reply to an earlier send could otherwise be
  skipped, because the listener starts at the latest offset.
- Sends and the completion of the returned future run on virtual threads, so blocking work in a continuation does
  not hold up the reply listener or the timer. The producer waits at most `producer-max-block` (5 s) for metadata.

### Publish an event or a reply that must not be lost (outbox)

```java
@Transactional
public void finishOperation(PaymentOperation op) {
    operations.save(op.succeeded());
    outbox.enqueue(KafkaOperations.CP_05_PAYMENT_OPERATION_RESULT.topic(), op.operationId(),   // contract §8.8 key
            KafkaEnvelope.event("payment.operation.result", op.correlationId(), result(op)));
}
```

`enqueue` throws unless a transaction on the service's own DataSource is active (JPA or JDBC).

The relay polls every 500 ms:

- An advisory lock lets one instance per database publish at a time.
- Each run takes only the oldest unpublished row of each record key, so messages about one order keep their order.
- A row the broker refuses gets `last_error` and retries with backoff (1 s, 2 s, 4 s … 5 min, ERROR log from the
  10th attempt). It blocks only later rows with the same key.
- A batch is sent asynchronously and confirmed under one `send-timeout`; if the broker is unreachable the run
  stops early.

For a read-only reply (CP-02, CP-03, CP-04) send directly with `EnvelopeSender`.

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
| `reply-consumer-group` | `<app>.replies.<INSTANCE>` | One group per instance; random suffix if `INSTANCE` is unset. |
| `producer-max-block` | `5s` | `max.block.ms` of the library's producer. |
| `migrate-schema` | `true` | Create the outbox and inbox tables (own Flyway history). |
| `retry.max-resends` | `3` | D1. |
| `retry.reply-timeout` | `5s` | D1. |
| `retry.ready-timeout` | `10s` | Longest a first send waits for the reply listener at startup. |
| `outbox.relay-enabled` | `true` | |
| `outbox.poll-interval` | `500ms` | |
| `outbox.batch-size` | `100` | |
| `outbox.send-timeout` | `10s` | Broker acknowledgement per row. |

Published outbox rows and old inbox rows are kept for now. A retention job is part of the deployment hardening.

## CP internal calls (M2-70)

For each operation below the two topics are `rs.cp.<operation>.request` and
`rs.cp.<operation>.response`. Types omit the `rs.cp.` prefix. Use the shared
envelope and match the correlation ID. A successful transport carries
`data: {status, body}`. A domain refusal carries the original error in
`data.body.error`. Never put customer contact data in application logs.

| Operation | Caller → responder | Caller wait | Replay rule |
| --- | --- | --- | --- |
| identity.contact | Booking, Notification → Identity | 2 s | Read by customer ID |
| booking.quote | Payment → Booking | 2 s | Check owner |
| booking.order | Payment → Booking | 2 s | Check owner and hold |
| booking.binding | Payment → Booking | 2 s | Match accepted order and reservation |
| payment.checkout | Booking → Payment | 5 s | Keep attemptKey |
| payment.refund | Booking → Payment | 5 s | Keep operationId |

Internal calls send once. Payment consumes checkout on three threads for the
three partitions and skips checkout requests at least five seconds old. Keep
host clocks synchronized. Partner operations retain D1 retries.

A timeout cancels the local wait only. A responder may already have committed.
Reconcile or retry with the original business key. A new correlation ID alone
does not protect a financial operation from duplication.

Provision the CP-only topics before deploying. Drain traffic and switch all
four services together. Roll back the same set together if any peer is missing.
For #59, route membership and booking requests through one Payment dispatcher
before enabling both. Two handlers sharing the checkout group can take each
other's messages. This branch implements booking checkout only.
