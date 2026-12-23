package vn.rmit.roomscanner.cp.booking.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.transaction.TransactionException;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * Spring's default drops a record after ten quick attempts. For Booking that would lose a
 * {@code payment.attempt.succeeded} during a database outage: the customer is charged and no PP-04 or refund follows. Database and transaction errors are
 * therefore retried with a capped backoff until they stop. A value the database refuses never succeeds, so that
 * record is logged and skipped, like any other error. Same rule as Notification's {@code KafkaErrorConfig}.
 */
@Configuration
public class KafkaErrorConfig {

    private static final Logger log = LoggerFactory.getLogger(KafkaErrorConfig.class);

    @Bean
    DefaultErrorHandler kafkaErrorHandler() {
        ExponentialBackOff backOff = new ExponentialBackOff(1_000, 2);
        backOff.setMaxInterval(30_000);
        DefaultErrorHandler handler = new DefaultErrorHandler(backOff);
        handler.defaultFalse();
        // Not only the transient types: a lost connection can surface as a non-transient DataAccessException.
        handler.addRetryableExceptions(DataAccessException.class, TransactionException.class);
        handler.addNotRetryableExceptions(DataIntegrityViolationException.class);
        handler.setRetryListeners((record, error, attempt) -> log.warn("Attempt {} failed for {}-{}@{}: {}", attempt,
                record.topic(), record.partition(), record.offset(), rootCause(error)));
        return handler;
    }

    static String rootCause(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause.toString();
    }
}
