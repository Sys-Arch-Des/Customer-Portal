package vn.rmit.roomscanner.cp.payment.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code cp.payment.reconciliation}: how Payment asks PayPal again about open outcomes (M2-31, D19).
 *
 * @param interval   how often the sweep runs
 * @param backoff    wait before the first repeat question for one attempt or refund; doubles after each answer
 *                   that settles nothing
 * @param maxBackoff upper limit of that wait
 * @param batch      attempts and refunds handled per run
 */
@ConfigurationProperties("cp.payment.reconciliation")
public record ReconciliationProperties(
        @DefaultValue("15s") Duration interval,
        @DefaultValue("10s") Duration backoff,
        @DefaultValue("10m") Duration maxBackoff,
        @DefaultValue("20") int batch) {
}
