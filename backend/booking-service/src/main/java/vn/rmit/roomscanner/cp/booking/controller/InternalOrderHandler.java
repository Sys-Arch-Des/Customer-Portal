package vn.rmit.roomscanner.cp.booking.controller;

import java.time.Instant;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.booking.domain.BookingException;
import vn.rmit.roomscanner.cp.booking.domain.OrderStatus;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.Money;
import vn.rmit.roomscanner.cp.booking.repository.OrderRepository;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository;
import vn.rmit.roomscanner.cp.booking.repository.QuoteRepository;
import vn.rmit.roomscanner.cp.messaging.InternalCalls;
import vn.rmit.roomscanner.cp.messaging.InternalResponder;

@Component
public class InternalOrderHandler {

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

    private final InternalResponder rpc;

    public InternalOrderHandler(InternalResponder rpc, OrderRepository orders, QuoteRepository quotes, PaidOrderRepository paidOrders) {
        this.rpc = rpc;
        this.orders = orders;
        this.quotes = quotes;
        this.paidOrders = paidOrders;
    }

    /**
     * {@code 200} only when PP accepted the order as reservation {@code bookingId}; otherwise
     * {@code 404 BINDING_NOT_FOUND} (unknown order, not accepted, another booking, or no parameter).
     */
    public Binding binding(String orderId, String bookingId) {
        UUID id;
        try {
            id = UUID.fromString(orderId);
        } catch (IllegalArgumentException notAnOrder) {
            throw bindingNotFound();
        }
        PaidOrderRepository.PaidOrder order = paidOrders.find(id)
                .filter(found -> found.status() == OrderStatus.BOOKING_ACCEPTED)
                .filter(found -> found.reservationId() != null && found.reservationId().equals(bookingId))
                .filter(found -> found.paymentId() != null)
                .orElseThrow(InternalOrderHandler::bindingNotFound);
        return new Binding(order.orderId(), order.reservationId(), order.customerId(), order.platformCode(),
                order.providerId(), order.paymentId(), order.paymentProvider(),
                new Money(order.totalMinor(), order.currency()), order.reservationStatus(), order.status().name());
    }

    private static BookingException bindingNotFound() {
        return new BookingException(HttpStatus.NOT_FOUND, "BINDING_NOT_FOUND",
                "No accepted booking matches this order and booking.");
    }

    /** {@code 404 ORDER_NOT_FOUND} for an unknown order or another customer's order. */
    public OrderPayment order(UUID orderId, UUID customerId) {
        OrderRepository.OrderRecord order = orders.find(orderId)
                .filter(found -> found.customerId().equals(customerId))
                .orElseThrow(() -> new BookingException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND",
                        "We couldn't find this booking."));
        String holdStatus = quotes.findByQuoteId(order.quoteId()).map(quote -> quote.status().name()).orElse(null);
        return new OrderPayment(order.orderId(), order.quoteId(), order.status().name(), order.closed(), holdStatus,
                order.quoteExpiresAt(), new Money(order.totalMinor(), order.currency()), order.paymentProvider(),
                order.platformCode(), order.providerId(), order.checkIn());
    }

    @KafkaListener(topics = "rs.cp.booking.order.request", groupId = "rs.cp.booking.internal",
            autoStartup = "${cp.internal.enabled:true}")
    public void onOrder(String raw) {
        rpc.handle(raw, InternalCalls.ORDER, body -> {
            try {
                return rpc.ok(order(UUID.fromString(body.path("orderId").asText()), UUID.fromString(body.path("customerId").asText())));
            } catch (BookingException e) {
                return rpc.error(e.status().value(), e.code(), e.getMessage());
            }
        });
    }

    @KafkaListener(topics = "rs.cp.booking.binding.request", groupId = "rs.cp.booking.internal",
            autoStartup = "${cp.internal.enabled:true}")
    public void onBinding(String raw) {
        rpc.handle(raw, InternalCalls.BINDING, body -> {
            try {
                return rpc.ok(binding(body.path("orderId").asText(), body.path("bookingId").asText()));
            } catch (BookingException e) {
                return rpc.error(e.status().value(), e.code(), e.getMessage());
            }
        });
    }
}
