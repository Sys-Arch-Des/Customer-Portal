package vn.rmit.roomscanner.cp.payment.booking;

import java.time.Instant;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import vn.rmit.roomscanner.cp.payment.booking.BookingQuotes.Money;
import vn.rmit.roomscanner.cp.payment.domain.PaymentException;

/**
 * Reads a customer's order from Booking ({@code GET /internal/v1/booking-orders/{orderId}}) for HTTP-30, so a new
 * attempt is priced from the stored order and only opened while the order is unpaid and its hold is held.
 */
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

    private final RestClient booking;

    public BookingOrders(@Qualifier("bookingRestClient") RestClient booking) {
        this.booking = booking;
    }

    /**
     * @throws PaymentException {@code 404 ORDER_NOT_FOUND} for an unknown or foreign order, {@code 503} when Booking
     *                          gives no usable answer
     */
    public OrderPayment find(UUID orderId, UUID customerId) {
        OrderPayment order;
        try {
            order = booking.get().uri("/internal/v1/booking-orders/{orderId}?customerId={customerId}", orderId,
                    customerId).retrieve().body(OrderPayment.class);
        } catch (RestClientResponseException response) {
            if (response.getStatusCode().value() == 404) {
                throw notFound();
            }
            throw unavailable();
        } catch (RestClientException unreachable) {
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
