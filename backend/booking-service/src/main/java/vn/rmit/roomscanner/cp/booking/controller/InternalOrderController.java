package vn.rmit.roomscanner.cp.booking.controller;

import java.time.Instant;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import vn.rmit.roomscanner.cp.booking.domain.BookingException;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.Money;
import vn.rmit.roomscanner.cp.booking.repository.OrderRepository;
import vn.rmit.roomscanner.cp.booking.repository.QuoteRepository;

/**
 * Service-to-service read of an order for HTTP-30 (M2-31). Payment starts a new attempt only for an open, unpaid
 * order whose PP hold is still {@code HELD} (contract §8.4, D5a), and prices it from here, never from the browser.
 * Reached through Eureka only; the Gateway has no {@code /internal/**} route.
 */
@RestController
public class InternalOrderController {

    /**
     * {@code status} is the CP order status; {@code closed} is true when Payment refused the first checkout and
     * the hold was released (decision B1). {@code holdStatus} and {@code expiresAt} are CP's view of PP's hold.
     */
    public record OrderPayment(UUID orderId, String quoteId, String status, boolean closed, String holdStatus,
                               Instant expiresAt, Money totalAmount, String paymentProvider) {
    }

    private final OrderRepository orders;
    private final QuoteRepository quotes;

    public InternalOrderController(OrderRepository orders, QuoteRepository quotes) {
        this.orders = orders;
        this.quotes = quotes;
    }

    /** {@code 404 ORDER_NOT_FOUND} for an unknown order or another customer's order. */
    @GetMapping("/internal/v1/booking-orders/{orderId}")
    public OrderPayment order(@PathVariable UUID orderId, @RequestParam UUID customerId) {
        OrderRepository.OrderRecord order = orders.find(orderId)
                .filter(found -> found.customerId().equals(customerId))
                .orElseThrow(() -> new BookingException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND",
                        "We couldn't find this booking."));
        String holdStatus = quotes.findByQuoteId(order.quoteId()).map(quote -> quote.status().name()).orElse(null);
        return new OrderPayment(order.orderId(), order.quoteId(), order.status().name(), order.closed(), holdStatus,
                order.quoteExpiresAt(), new Money(order.totalMinor(), order.currency()), order.paymentProvider());
    }
}
