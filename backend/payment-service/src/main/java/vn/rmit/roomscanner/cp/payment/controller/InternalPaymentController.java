package vn.rmit.roomscanner.cp.payment.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import vn.rmit.roomscanner.cp.payment.dto.Payments.BookingPaymentRequest;
import vn.rmit.roomscanner.cp.payment.dto.Payments.Checkout;
import vn.rmit.roomscanner.cp.payment.service.CheckoutService;

/**
 * Service-to-service routes. Booking reaches them through Eureka inside the CP network; the Gateway has no route
 * for {@code /internal/**}, so the browser cannot.
 */
@RestController
public class InternalPaymentController {

    private final CheckoutService checkouts;

    public InternalPaymentController(CheckoutService checkouts) {
        this.checkouts = checkouts;
    }

    /** First pay-now attempt of a booking order. {@code 201}, also when the same {@code attemptKey} is replayed. */
    @PostMapping("/internal/v1/booking-payments")
    public ResponseEntity<Checkout> bookingPayment(@RequestBody(required = false) BookingPaymentRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(checkouts.startBookingPayment(request));
    }
}
