package vn.rmit.roomscanner.cp.messaging.outbox;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishes committed outbox rows, at least once and in order per message key.
 *
 * <ul>
 *   <li><b>One relay at a time.</b> A run takes a transaction-scoped advisory lock, so with several service
 *       instances only one publishes; the others skip the run.</li>
 *   <li><b>Order per key.</b> A run publishes only the oldest unpublished row of each key (the business ID), so a
 *       later message about an order never overtakes an earlier one. Rows without a key are independent.</li>
 *   <li><b>Failures stay local.</b> A row the broker refuses (missing topic, ACL) gets {@code last_error} and
 *       waits with exponential backoff (1 s … 5 min); it blocks only its own key, never other keys.</li>
 *   <li><b>Bounded runs.</b> A run sends its batch asynchronously and waits for all acknowledgements under one
 *       {@code sendTimeout}. If a send shows the broker is unreachable, the run stops sending.</li>
 * </ul>
 *
 * <p>A row is marked published only after the broker acknowledges it. If the process stops in between, the row is
 * sent again with the same messageId and the consumer's inbox drops it.
 */
public final class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    /** Transaction-scoped advisory lock that allows one relay per database at a time. */
    public static final String RELAY_LOCK = "SELECT pg_try_advisory_xact_lock(hashtext('cp_messaging_outbox_relay'))";
    private static final String CLAIM = """
            SELECT id, topic, message_key, envelope
            FROM (SELECT DISTINCT ON (COALESCE(message_key, 'id:' || id))
                         id, topic, message_key, envelope::text AS envelope, next_attempt_at
                  FROM outbox_event
                  WHERE published_at IS NULL
                  ORDER BY COALESCE(message_key, 'id:' || id), id) AS oldest_per_key
            WHERE next_attempt_at <= now()
            ORDER BY id
            LIMIT ?
            """;
    private static final String MARK_PUBLISHED = """
            UPDATE outbox_event
            SET published_at = now(), publish_attempts = publish_attempts + 1, last_error = NULL
            WHERE id = ?
            """;
    private static final String MARK_FAILED = """
            UPDATE outbox_event
            SET publish_attempts = publish_attempts + 1,
                last_error = ?,
                next_attempt_at = now() + make_interval(secs => LEAST(300, power(2, LEAST(publish_attempts, 9))))
            WHERE id = ?
            RETURNING publish_attempts
            """;
    private static final int ALERT_AFTER_ATTEMPTS = 10;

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
            if (!Boolean.TRUE.equals(jdbc.queryForObject(RELAY_LOCK, Boolean.class))) {
                return 0; // another instance is publishing
            }
            List<Row> rows = jdbc.query(CLAIM, (rs, n) -> new Row(rs.getLong("id"), rs.getString("topic"),
                    rs.getString("message_key"), rs.getString("envelope")), batchSize);
            List<Sent> sent = sendAll(rows);
            return confirm(sent);
        });
        return published == null ? 0 : published;
    }

    private List<Sent> sendAll(List<Row> rows) {
        List<Sent> sent = new ArrayList<>(rows.size());
        for (Row row : rows) {
            CompletableFuture<?> ack;
            try {
                ack = kafka.send(row.topic(), row.key(), row.envelope());
            } catch (RuntimeException e) {
                ack = CompletableFuture.failedFuture(e);
            }
            sent.add(new Sent(row, ack));
            if (brokerUnreachable(ack)) {
                break; // the producer already waited max.block.ms; the remaining rows wait for the next run
            }
        }
        return sent;
    }

    private int confirm(List<Sent> sent) {
        long deadline = System.nanoTime() + sendTimeout.toNanos();
        int published = 0;
        for (Sent item : sent) {
            try {
                item.ack().get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                jdbc.update(MARK_PUBLISHED, item.row().id());
                published++;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (ExecutionException e) {
                markFailed(item.row(), describe(e));
            } catch (TimeoutException e) {
                markFailed(item.row(), "no broker acknowledgement within " + sendTimeout.toMillis() + " ms");
            }
        }
        return published;
    }

    private void markFailed(Row row, String error) {
        String truncated = error.length() > 1000 ? error.substring(0, 1000) : error;
        Integer attempts = jdbc.queryForObject(MARK_FAILED, Integer.class, truncated, row.id());
        if (attempts != null && attempts >= ALERT_AFTER_ATTEMPTS) {
            log.error("Outbox row {} to {} (key {}) still not published after {} attempts: {}", row.id(),
                    row.topic(), row.key(), attempts, truncated);
        } else {
            log.warn("Outbox row {} to {} not published, will retry with backoff: {}", row.id(), row.topic(),
                    truncated);
        }
    }

    /** Outermost and root cause, e.g. "KafkaException: Send failed ← InvalidTopicException: ...". */
    private static String describe(Throwable failure) {
        Throwable outer = failure.getCause() != null ? failure.getCause() : failure;
        Throwable root = outer;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root == outer ? outer.toString() : outer + " <- " + root;
    }

    private static boolean brokerUnreachable(CompletableFuture<?> ack) {
        if (!ack.isCompletedExceptionally()) {
            return false;
        }
        Throwable cause = ack.handle((ok, error) -> error).join();
        while (cause != null) {
            if (cause instanceof org.apache.kafka.common.errors.TimeoutException) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    private record Row(long id, String topic, String key, String envelope) {
    }

    private record Sent(Row row, CompletableFuture<?> ack) {
    }
}
