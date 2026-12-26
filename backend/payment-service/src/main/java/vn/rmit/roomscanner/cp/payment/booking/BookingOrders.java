package vn.rmit.roomscanner.cp.payment.booking;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.InternalCalls;
import vn.rmit.roomscanner.cp.payment.booking.BookingQuotes.Money;
import vn.rmit.roomscanner.cp.payment.domain.PaymentException;

/** CP-only Kafka booking.order request/reply. */
@Component
public class BookingOrders {

    /**
     * Booking's view; {@code closed} means Payment refused the first checkout and the hold was released (B1).
     * {@code platformCode}, {@code providerId} and {@code checkIn} (M2-41) choose escrow for an order without an
     * earlier attempt; an older Booking omits them, and the attempt is then pay-now.
     */
    public record OrderPayment(UUID orderId, String quoteId, String status, boolean closed, String holdStatus,
                               Instant expiresAt, Money totalAmount, String paymentProvider, String platformCode,
                               String providerId, java.time.LocalDate checkIn) {
    }

    private final InternalCalls calls;
    private final EnvelopeCodec codec;

    public BookingOrders(InternalCalls calls, EnvelopeCodec codec) {
        this.calls = calls;
        this.codec = codec;
    }

    /**
     * @throws PaymentException {@code 404 ORDER_NOT_FOUND} for an unknown or foreign order, {@code 503} when Booking
     *                          gives no usable answer
     */
    public OrderPayment find(UUID orderId, UUID customerId) {
        OrderPayment order;
        try {
            order = calls.call(InternalCalls.ORDER, orderId.toString(), Map.of("orderId", orderId, "customerId", customerId))
                    .read(codec, OrderPayment.class);
        } catch (InternalCalls.Refusal e) {
            if (e.status == 404) throw notFound();
            throw unavailable();
        } catch (RuntimeException invalid) {
            throw unavailable();
        }
        if (order == null || !orderId.equals(order.orderId()) || order.status() == null || order.quoteId() == null
                || order.expiresAt() == null || order.paymentProvider() == null || order.totalAmount() == null
                || order.totalAmount().amount() == null || order.totalAmount().currency() == null) {
            throw unavailable();
        }
        return order;
    }

    public static PaymentException notFound() {
        return new PaymentException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "We couldn't find this booking.");
    }

    private static PaymentException unavailable() {
        return PaymentException.unavailable("BOOKING_TEMPORARILY_UNAVAILABLE",
                "Payment is temporarily unavailable for this booking. Try again in a moment.");
    }
}
