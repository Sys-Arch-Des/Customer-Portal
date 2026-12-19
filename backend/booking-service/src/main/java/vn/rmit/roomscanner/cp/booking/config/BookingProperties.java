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
 */
@ConfigurationProperties("cp.booking")
public record BookingProperties(
        @DefaultValue("platform-14") String platformId,
        @DefaultValue Payment payment,
        @DefaultValue Release release,
        @DefaultValue("24h") Duration idempotencyRetention) {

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
}
