package vn.rmit.roomscanner.cp.messaging.inbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;

/**
 * Inbox deduplication by messageId. Kafka delivers at least once and the outbox relay may republish a row, so the
 * same messageId can arrive more than once; the handler runs for the first copy only.
 *
 * <p>The inbox row and the handler's database changes commit in one transaction (joined if the caller already has
 * one). If the handler throws, both roll back and the redelivered message is processed again.
 *
 * <p>An intentional resend has a new messageId and is <em>not</em> dropped here. Handlers stay idempotent on the
 * business ID (orderId, quoteId, operationId) as the contract requires.
 */
public final class InboxDeduplicator {

    private static final Logger log = LoggerFactory.getLogger(InboxDeduplicator.class);

    private static final String CLAIM = """
            INSERT INTO inbox_message (consumer, message_id, message_type)
            VALUES (?, ?, ?)
            ON CONFLICT (consumer, message_id) DO NOTHING
            """;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public InboxDeduplicator(JdbcTemplate jdbc, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.transaction = transaction;
    }

    /**
     * @param consumer name of the handler, e.g. {@code booking-service.cp-01}; two handlers of the same message
     *                 deduplicate independently
     * @return {@code true} if the handler ran, {@code false} if this messageId was already processed
     */
    public boolean processOnce(String consumer, KafkaEnvelope<?> envelope, Runnable handler) {
        Boolean processed = transaction.execute(status -> {
            if (jdbc.update(CLAIM, consumer, envelope.messageId(), envelope.type()) == 0) {
                log.debug("{} skipped duplicate message {} ({})", consumer, envelope.messageId(), envelope.type());
                return false;
            }
            handler.run();
            return true;
        });
        return Boolean.TRUE.equals(processed);
    }
}
