package vn.rmit.roomscanner.cp.notification.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.transaction.TransactionException;
import org.springframework.util.backoff.ExponentialBackOff;

/* Spring's default drops a message after ten quick attempts, which would lose confirmations during a database
 * outage. Database errors are retried until they stop. A value the database refuses never succeeds, so that message
 * is logged and skipped, like any other error.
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
        // Not only the transient types: a lost connection can surface as JpaSystemException, which is not one of them.
        handler.addRetryableExceptions(DataAccessException.class, TransactionException.class);
        handler.addNotRetryableExceptions(DataIntegrityViolationException.class);
        handler.setRetryListeners((message, error, attempt) -> log.warn("Attempt {} failed for {}-{}@{}: {}", attempt,
                message.topic(), message.partition(), message.offset(), rootCause(error)));
        return handler;
    }

    private static String rootCause(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause.toString();
    }
}