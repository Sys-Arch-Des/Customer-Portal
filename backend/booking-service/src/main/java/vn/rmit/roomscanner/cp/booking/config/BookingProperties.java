package vn.rmit.roomscanner.cp.booking.config;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Booking settings under {@code cp.booking}.
 *
 * @param platformId CP's platform code sent as {@code platformId} on PP-08 (PP v0.6 §1.4); the PP-10
 *                   request has no {@code platformId}
 * @param payment    where Booking starts the first payment attempt of an order (Payment Service, M2-19)
 * @param release    resend policy for PP-10 requests queued in the outbox
 * @param idempotencyRetention how long an HTTP-19 {@code Idempotency-Key} replays its first response
 * @param submission  PP-04 and PP-06b sending, resending and reconciliation (M2-30)
 * @param compensation the one refund after a definitive PP-04 rejection (M2-30)
 * @param identity    where Booking reads the customer's current email for PP-04
 * @param cancellation PP-05 resend policy for customer cancellations (M2-40)
 */
@ConfigurationProperties("cp.booking")
public record BookingProperties(
        @DefaultValue("platform-14") String platformId,
        @DefaultValue Payment payment,
        @DefaultValue Release release,
        @DefaultValue("24h") Duration idempotencyRetention,
        @DefaultValue Submission submission,
        @DefaultValue Compensation compensation,
        @DefaultValue Identity identity,
        @DefaultValue Cancellation cancellation) {

    /**
     * @param baseUrl      Payment Service base URL; {@code http://payment-service} resolves through Eureka
     * @param loadBalanced resolve {@code baseUrl} through the discovery client (off in tests with a local stub)
     * @param timeout      connect and read timeout for one call
     */
    public record Payment(
            @DefaultValue("http://payment-service") URI baseUrl,
            @DefaultValue("true") boolean loadBalanced,
            @DefaultValue("5s") Duration timeout) {
    }

    /**
     * @param resendAfter time without a reply before the same PP-10 is sent again (D1: 5 s per attempt)
     * @param maxAttempts first send plus resends (D1: 1 + 3)
     */
    public record Release(
            @DefaultValue("5s") Duration resendAfter,
            @DefaultValue("4") int maxAttempts) {
    }

    /**
     * @param resendAfter      time without a PP-04 or PP-06b reply before the same request is sent again (D1: 5 s)
     * @param maxAttempts      first send plus resends (D1: 1 + 3); then the order is reconciled
     * @param identityRetry    wait after Identity did not give the customer's email
     * @param reconcileBackoff first wait between PP-06b rounds; doubles each round
     * @param reconcileMax     longest wait between PP-06b rounds
     */
    public record Submission(
            @DefaultValue("5s") Duration resendAfter,
            @DefaultValue("4") int maxAttempts,
            @DefaultValue("10s") Duration identityRetry,
            @DefaultValue("10s") Duration reconcileBackoff,
            @DefaultValue("5m") Duration reconcileMax) {
    }

    /**
     * @param lease   how long one worker owns a refund call before another may try (longer than its timeout)
     * @param backoff first wait after Payment had no final answer; doubles each time
     * @param maxBackoff longest wait between refund calls
     */
    public record Compensation(
            @DefaultValue("1m") Duration lease,
            @DefaultValue("10s") Duration backoff,
            @DefaultValue("5m") Duration maxBackoff) {
    }

    /**
     * @param baseUrl      Identity base URL; {@code http://identity-service} resolves through Eureka
     * @param loadBalanced resolve {@code baseUrl} through the discovery client (off in tests with a local stub)
     */
    public record Identity(
            @DefaultValue("http://identity-service") URI baseUrl,
            @DefaultValue("true") boolean loadBalanced) {
    }

    /**
     * A PP-05 is sent once and resent with the same correlationId, payload and {@code cancellationId}: D1's
     * {@code maxAttempts} sends {@code resendAfter} apart, then later rounds with a doubling wait from
     * {@code backoff} up to {@code maxBackoff} until PP answers. The request is never given up or replaced.
     */
    public record Cancellation(
            @DefaultValue("5s") Duration resendAfter,
            @DefaultValue("4") int maxAttempts,
            @DefaultValue("30s") Duration backoff,
            @DefaultValue("10m") Duration maxBackoff) {
    }
}
