package vn.rmit.roomscanner.cp.messaging.outbox;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishes committed outbox rows in insert order, at least once.
 *
 * <p>Rows are claimed with {@code FOR UPDATE SKIP LOCKED}, so two instances of a service never publish the same
 * row at the same time. A row is marked published only after the broker acknowledges it. If the process stops
 * between the acknowledgement and the update, the row is sent again with the same messageId and the consumer's
 * inbox drops it. On the first failure the batch stops, so later rows do not overtake an earlier one.
 */
public final class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private static final String CLAIM = """
            SELECT id, topic, message_key, envelope::text AS envelope
            FROM outbox_event
            WHERE published_at IS NULL
            ORDER BY id
            LIMIT ?
            FOR UPDATE SKIP LOCKED
            """;
    private static final String MARK_PUBLISHED = """
            UPDATE outbox_event
            SET published_at = now(), publish_attempts = publish_attempts + 1, last_error = NULL
            WHERE id = ?
            """;
    private static final String MARK_FAILED = """
            UPDATE outbox_event SET publish_attempts = publish_attempts + 1, last_error = ? WHERE id = ?
            """;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final KafkaTemplate<String, String> kafka;
    private final int batchSize;
    private final Duration sendTimeout;

    public OutboxRelay(JdbcTemplate jdbc, TransactionTemplate transaction, KafkaTemplate<String, String> kafka,
                       int batchSize, Duration sendTimeout) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.kafka = kafka;
        this.batchSize = batchSize;
        this.sendTimeout = sendTimeout;
    }

    /** Publishes up to one batch of pending rows. Returns how many were published. */
    public int publishPending() {
        Integer published = transaction.execute(status -> {
            List<Row> rows = jdbc.query(CLAIM, (rs, n) -> new Row(rs.getLong("id"), rs.getString("topic"),
                    rs.getString("message_key"), rs.getString("envelope")), batchSize);
            int sent = 0;
            for (Row row : rows) {
                try {
                    kafka.send(row.topic(), row.key(), row.envelope())
                            .get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
                    jdbc.update(MARK_PUBLISHED, row.id());
                    sent++;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (ExecutionException | TimeoutException e) {
                    String error = e.getCause() != null ? e.getCause().toString() : e.toString();
                    log.warn("Outbox row {} to {} not published, will retry: {}", row.id(), row.topic(), error);
                    jdbc.update(MARK_FAILED, error.length() > 1000 ? error.substring(0, 1000) : error, row.id());
                    break;
                }
            }
            return sent;
        });
        return published == null ? 0 : published;
    }

    private record Row(long id, String topic, String key, String envelope) {
    }
}
