package vn.rmit.roomscanner.cp.payment.messaging;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * CP-internal events from Payment (contract §8.4: "queues its internal Kafka event in the Payment outbox"). They
 * are not part of the CP↔PP index. Booking (M2-30) and Membership (M2-35) consume them; the key is the order or
 * purchase ID, so events of one order stay in order.
 */
public final class PaymentEvents {

    public static final String TOPIC = "rs.cp.payment.events";
    public static final String SUCCEEDED = "payment.attempt.succeeded";

    private PaymentEvents() {
    }

    public record Money(long amount, String currency) {
    }

    /**
     * The verified winning attempt of an order. {@code captureReference} is the completed PayPal capture ID and
     * {@code merchantReference} the order ID, both carried unchanged into PP-04. {@code amount} is the quote and
     * {@code gatewayAmount} what PayPal captured; {@code fxRate} (quote-currency units per 1 USD) and
     * {@code fxQuoteId} (PayPal's {@code fx_id}, null for the fixed rate) are null when nothing was converted (D28).
     */
    public record Succeeded(UUID paymentId, String purpose, UUID purposeRefId, UUID customerId, String paymentProvider,
                            String paymentStatus, Money amount, Money gatewayAmount, String captureReference,
                            String merchantReference, Instant paidAt, BigDecimal fxRate, String fxQuoteId) {
    }
}
