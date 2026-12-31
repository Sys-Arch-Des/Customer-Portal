package vn.rmit.roomscanner.cp.messaging.outbox;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;

/**
 * Transactional outbox: stores a message in {@code outbox_event} inside the caller's transaction. The message is
 * published by {@link OutboxRelay} only after that transaction commits, and never if it rolls back.
 *
 * <pre>{@code
 * @Transactional
 * public void recordOutcome(...) {
 *     orders.save(order);                                              // business change
 *     outbox.enqueue(CP_05.topic(), bookingId, KafkaEnvelope.event(...)); // same transaction
 * }
 * }</pre>
 */
public final class OutboxWriter {

    private static final String INSERT = """
            INSERT INTO outbox_event (message_id, topic, message_key, message_type, envelope)
            VALUES (?, ?, ?, ?, ?::jsonb)
            """;
    
    private static final String DISCARD = """
            DELETE FROM outbox_event WHERE topic = ? AND message_key = ? AND published_at IS NULL
            """;

    private final JdbcTemplate jdbc;
    private final EnvelopeCodec codec;

    public OutboxWriter(JdbcTemplate jdbc, EnvelopeCodec codec) {
        this.jdbc = jdbc;
        this.codec = codec;
    }

    /**
     * @param key Kafka record key: the business ID, so messages about one order stay in order on one partition
     * @throws IllegalStateException if no transaction on this service's database is active, because the
     *                               message would not be atomic with the business change
     */
    public void enqueue(String topic, String key, KafkaEnvelope<?> envelope) {
        requireTransaction("enqueue");
        jdbc.update(INSERT, envelope.messageId(), topic, key, envelope.type(), codec.encode(envelope));
    }

    /* Drops the messages with this key that the relay has not published yet, because the business change makes them
     * obsolete. A message the relay is sending at this moment can still go out.
     *
     * @return how many were dropped
     * @throws IllegalStateException if no transaction on this service's database is active
     */
    public int discard(String topic, String key) {
        requireTransaction("discard");
        return jdbc.update(DISCARD, topic, key);
    }

    private void requireTransaction(String method) {
        // The transaction must hold a connection of this DataSource: a transaction on another database (e.g. an
        // account shard) would let the insert commit on its own.
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.hasResource(jdbc.getDataSource())) {
            throw new IllegalStateException("OutboxWriter." + method + " must run inside the transaction that "
                    + "makes the business change on the service's own database");
        }
    }
}
