package vn.rmit.roomscanner.cp.payment.controller;

import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import vn.rmit.roomscanner.cp.payment.booking.BookingOrders;
import vn.rmit.roomscanner.cp.payment.dto.Payments.AttemptRequest;
import vn.rmit.roomscanner.cp.payment.dto.Payments.AttemptStarted;
import vn.rmit.roomscanner.cp.payment.dto.Payments.Envelope;
import vn.rmit.roomscanner.cp.payment.service.PaymentAttemptService;

/**
 * HTTP-30 {@code POST /api/v1/bookings/{orderId}/payment-attempts}. The Gateway routes this path to Payment before
 * the general Booking route and injects the verified customer (contract §8.4).
 */
@RestController
public class PaymentAttemptController {

    private final PaymentAttemptService attempts;

    public PaymentAttemptController(PaymentAttemptService attempts) {
        this.attempts = attempts;
    }

    @PostMapping("/api/v1/bookings/{orderId}/payment-attempts")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Envelope<AttemptStarted> start(@RequestHeader HttpHeaders headers, @PathVariable String orderId,
                                          @RequestBody(required = false) AttemptRequest body) {
        UUID customer = PaymentController.customer(headers);
        UUID order;
        try {
            order = UUID.fromString(orderId);
        } catch (IllegalArgumentException unknown) {
            throw BookingOrders.notFound();
        }
        return new Envelope<>(attempts.start(customer, order, headers.getFirst("Idempotency-Key"), body));
    }
}
