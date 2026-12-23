package vn.rmit.roomscanner.cp.payment.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import vn.rmit.roomscanner.cp.payment.dto.Payments.BookingPaymentRequest;
import vn.rmit.roomscanner.cp.payment.dto.Payments.Checkout;
import vn.rmit.roomscanner.cp.payment.dto.Payments.Refund;
import vn.rmit.roomscanner.cp.payment.dto.Payments.RefundRequest;
import vn.rmit.roomscanner.cp.payment.service.CheckoutService;
import vn.rmit.roomscanner.cp.payment.service.RefundService;

/**
 * Service-to-service routes. Booking reaches them through Eureka inside the CP network; the Gateway has no route
 * for {@code /internal/**}, so the browser cannot.
 */
@RestController
public class InternalPaymentController {

    private final CheckoutService checkouts;
    private final RefundService refunds;

    public InternalPaymentController(CheckoutService checkouts, RefundService refunds) {
        this.checkouts = checkouts;
        this.refunds = refunds;
    }

    /** First pay-now attempt of a booking order. {@code 201}, also when the same {@code attemptKey} is replayed. */
    @PostMapping("/internal/v1/booking-payments")
    public ResponseEntity<Checkout> bookingPayment(@RequestBody(required = false) BookingPaymentRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(checkouts.startBookingPayment(request));
    }

    /**
     * Full refund of the order's winning capture after PP definitively rejected it (contract §8.6, M2-30).
     * {@code 200} with {@code PENDING}, {@code SUCCEEDED} or {@code FAILED}; repeat {@code PENDING} with the same
     * {@code operationId}.
     */
    @PostMapping("/internal/v1/booking-payments/{paymentId}/refunds")
    public Refund refund(@PathVariable java.util.UUID paymentId, @RequestBody(required = false) RefundRequest request) {
        return refunds.refund(paymentId, request);
    }
}
