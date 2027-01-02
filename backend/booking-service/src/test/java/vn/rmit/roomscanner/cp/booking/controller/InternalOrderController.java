package vn.rmit.roomscanner.cp.booking.controller;

import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Service-to-service reads for Payment: the order for HTTP-30 (M2-31) and the accepted booking a PP-09 must match
 * (M2-40, contract §8.8 R4). For HTTP-30, Payment starts a new attempt only for an open, unpaid
 * order whose PP hold is still {@code HELD} (contract §8.4, D5a), and prices it from here, never from the browser.
 * Reached through Eureka only; the Gateway has no {@code /internal/**} route.
 */
@RestController
public class InternalOrderController {
    private final InternalOrderHandler handler;
    public InternalOrderController(InternalOrderHandler handler) {
        this.handler = handler;
    }

    /**
     * {@code 200} only when PP accepted the order as reservation {@code bookingId}; otherwise
     * {@code 404 BINDING_NOT_FOUND} (unknown order, not accepted, another booking, or no parameter).
     */
    @GetMapping("/internal/v1/booking-orders/{orderId}/binding")
    public InternalOrderHandler.Binding binding(@PathVariable String orderId, @RequestParam(required = false) String bookingId) {
        return handler.binding(orderId, bookingId);
    }

    /** {@code 404 ORDER_NOT_FOUND} for an unknown order or another customer's order. */
    @GetMapping("/internal/v1/booking-orders/{orderId}")
    public InternalOrderHandler.OrderPayment order(@PathVariable UUID orderId, @RequestParam UUID customerId) {
        return handler.order(orderId, customerId);
    }
}
