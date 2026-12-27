package vn.rmit.roomscanner.cp.payment.controller;

import java.util.UUID;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.messaging.InternalCalls;
import vn.rmit.roomscanner.cp.messaging.InternalResponder;
import vn.rmit.roomscanner.cp.payment.domain.PaymentException;
import vn.rmit.roomscanner.cp.payment.dto.Payments.BookingPaymentRequest;
import vn.rmit.roomscanner.cp.payment.dto.Payments.Checkout;
import vn.rmit.roomscanner.cp.payment.dto.Payments.Refund;
import vn.rmit.roomscanner.cp.payment.dto.Payments.RefundRequest;
import vn.rmit.roomscanner.cp.payment.service.CheckoutService;
import vn.rmit.roomscanner.cp.payment.service.RefundService;

@Component
public class InternalPaymentHandler {

    private final CheckoutService checkouts;
    private final RefundService refunds;

    private final InternalResponder rpc;

    public InternalPaymentHandler(InternalResponder rpc, CheckoutService checkouts, RefundService refunds) {
        this.rpc = rpc;
        this.checkouts = checkouts;
        this.refunds = refunds;
    }

    /** First pay-now attempt of a booking order. {@code 201}, also when the same {@code attemptKey} is replayed. */
    public Checkout bookingPayment(BookingPaymentRequest request) {
        return checkouts.startBookingPayment(request);
    }

    /**
     * Full refund of the order's winning capture after PP definitively rejected it (contract §8.6, M2-30).
     * {@code 200} with {@code PENDING}, {@code SUCCEEDED} or {@code FAILED}; repeat {@code PENDING} with the same
     * {@code operationId}.
     */
    public Refund refund(java.util.UUID paymentId, RefundRequest request) {
        return refunds.refund(paymentId, request);
    }

    @KafkaListener(topics = "rs.cp.payment.checkout.request", concurrency = "3", groupId = "rs.cp.payment.internal",
            autoStartup = "${cp.internal.enabled:true}")
    public void onCheckout(String raw) {
        rpc.handle(raw, InternalCalls.CHECKOUT, body -> {
            try {
                return rpc.ok(bookingPayment(rpc.codec().convert(body, BookingPaymentRequest.class)));
            } catch (PaymentException e) {
                return rpc.error(e.status().value(), e.code(), e.getMessage());
            }
        });
    }

    @KafkaListener(topics = "rs.cp.payment.refund.request", groupId = "rs.cp.payment.internal",
            autoStartup = "${cp.internal.enabled:true}")
    public void onRefund(String raw) {
        rpc.handle(raw, InternalCalls.REFUND, body -> {
            try {
                return rpc.ok(refund(UUID.fromString(body.path("paymentId").asText()), rpc.codec().convert(body.path("request"), RefundRequest.class)));
            } catch (PaymentException e) {
                return rpc.error(e.status().value(), e.code(), e.getMessage());
            }
        });
    }
}
