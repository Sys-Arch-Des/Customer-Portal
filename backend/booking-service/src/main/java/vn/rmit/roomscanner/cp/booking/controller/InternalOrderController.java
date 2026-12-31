package vn.rmit.roomscanner.cp.booking.controller;

import java.time.Instant;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import vn.rmit.roomscanner.cp.booking.domain.BookingException;
import vn.rmit.roomscanner.cp.booking.domain.OrderStatus;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.Money;
import vn.rmit.roomscanner.cp.booking.repository.OrderRepository;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository;
import vn.rmit.roomscanner.cp.booking.repository.QuoteRepository;

/**
 * Service-to-service reads for Payment: the order for HTTP-30 (M2-31) and the accepted booking a PP-09 must match
 * (M2-40, contract §8.8 R4). For HTTP-30, Payment starts a new attempt only for an open, unpaid
 * order whose PP hold is still {@code HELD} (contract §8.4, D5a), and prices it from here, never from the browser.
 * Reached through Eureka only; the Gateway has no {@code /internal/**} route.
 */
@RestController
public class InternalOrderController {

    /**
     * {@code status} is the CP order status; {@code closed} is true when Payment refused the first checkout and
     * the hold was released (decision B1). {@code holdStatus} and {@code expiresAt} are CP's view of PP's hold.
     * {@code platformCode}, {@code providerId} and {@code checkIn} (M2-41, additive) let Payment choose escrow for
     * an order without an earlier attempt.
     */
    public record OrderPayment(UUID orderId, String quoteId, String status, boolean closed, String holdStatus,
                               Instant expiresAt, Money totalAmount, String paymentProvider, String platformCode,
                               String providerId, java.time.LocalDate checkIn) {
    }

    /**
     * The accepted booking Payment checks every PP-09 against (M2-40). {@code platformId} is the PP platform code the
     * booking was made on; {@code cpPaymentId} is the order's winning payment; {@code reservationStatus} is PP's.
     */
    public record Binding(UUID orderId, String bookingId, UUID customerId, String platformId, String providerId,
                          UUID cpPaymentId, String paymentProvider, Money totalAmount, String reservationStatus,
                          String orderStatus) {
    }

    private final OrderRepository orders;
    private final QuoteRepository quotes;
    private final PaidOrderRepository paidOrders;

    public InternalOrderController(OrderRepository orders, QuoteRepository quotes, PaidOrderRepository paidOrders) {
        this.orders = orders;
        this.quotes = quotes;
        this.paidOrders = paidOrders;
    }

    /**
     * {@code 200} only when PP accepted the order as reservation {@code bookingId}; otherwise
     * {@code 404 BINDING_NOT_FOUND} (unknown order, not accepted, another booking, or no parameter).
     */
    @GetMapping("/internal/v1/booking-orders/{orderId}/binding")
    public Binding binding(@PathVariable String orderId, @RequestParam(required = false) String bookingId) {
        UUID id;
        try {
            id = UUID.fromString(orderId);
        } catch (IllegalArgumentException notAnOrder) {
            throw bindingNotFound();
        }
        PaidOrderRepository.PaidOrder order = paidOrders.find(id)
                .filter(found -> !found.shared() && found.status() == OrderStatus.BOOKING_ACCEPTED)
                .filter(found -> found.reservationId() != null && found.reservationId().equals(bookingId))
                .filter(found -> found.paymentId() != null)
                .orElseThrow(InternalOrderController::bindingNotFound);
        return new Binding(order.orderId(), order.reservationId(), order.customerId(), order.platformCode(),
                order.providerId(), order.paymentId(), order.paymentProvider(),
                new Money(order.totalMinor(), order.currency()), order.reservationStatus(), order.status().name());
    }

    private static BookingException bindingNotFound() {
        return new BookingException(HttpStatus.NOT_FOUND, "BINDING_NOT_FOUND",
                "No accepted booking matches this order and booking.");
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
                order.quoteExpiresAt(), new Money(order.totalMinor(), order.currency()), order.paymentProvider(),
                order.platformCode(), order.providerId(), order.checkIn());
    }
}
