package vn.rmit.roomscanner.cp.payment.service;

import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import vn.rmit.roomscanner.cp.payment.domain.PaymentException;
import vn.rmit.roomscanner.cp.payment.domain.PaymentPurpose;
import vn.rmit.roomscanner.cp.payment.domain.PaymentStatus;
import vn.rmit.roomscanner.cp.payment.dto.Payments.Refund;
import vn.rmit.roomscanner.cp.payment.dto.Payments.RefundRequest;
import vn.rmit.roomscanner.cp.payment.psp.AdapterRegistry;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.PspUnavailable;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.RefundResult;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository.PaymentRecord;
import vn.rmit.roomscanner.cp.payment.repository.RefundRepository;
import vn.rmit.roomscanner.cp.payment.repository.RefundRepository.RefundRecord;
import vn.rmit.roomscanner.cp.payment.repository.RefundRepository.Status;

/**
 * Refunds a booking's winning capture once, after PP definitively rejected the order (contract §8.6, M2-30).
 *
 * <p>A late extra success of an order is returned the same way by Payment itself ({@link #compensateLate}).
 *
 * <p>Only Booking calls {@link #refund}, for the winner of its own order, with the full captured amount. The refund row is
 * committed before PayPal is called, and PayPal receives {@code cp-<operationId>} as {@code PayPal-Request-Id}, so a
 * retry after a timeout or a crash returns PayPal's first refund instead of a second one. A different
 * {@code operationId} for the same payment is refused.
 */
@Service
public class RefundService {

    private static final Logger log = LoggerFactory.getLogger(RefundService.class);
    private static final Pattern OPERATION_ID = Pattern.compile("[A-Za-z0-9_.:-]{8,80}");
    private static final java.util.Set<String> REASONS = java.util.Set.of("BOOKING_REJECTED", "PMS_CANCELLATION");
    public static final String LATE_SUCCESS = "LATE_SUCCESS_REQUIRES_COMPENSATION";

    private final PaymentRepository payments;
    private final RefundRepository refunds;
    private final AdapterRegistry registry;
    private final TransactionTemplate transaction;

    public RefundService(PaymentRepository payments, RefundRepository refunds, AdapterRegistry registry,
                         TransactionTemplate transaction) {
        this.payments = payments;
        this.refunds = refunds;
        this.registry = registry;
        this.transaction = transaction;
    }

    private record Claim(PaymentRecord payment, RefundRecord refund) {
    }

    public Refund refund(UUID paymentId, RefundRequest request) {
        validate(request);
        return run(paymentId, transaction.execute(status -> claim(paymentId, request)));
    }

    /**
     * Returns a late extra success (M2-31, contract §8.4 late-success rules 2 and 4). SettlementService created the
     * refund row in the transaction that recorded the charge; this asks PayPal, again with the same request ID until
     * PayPal answers definitively. Called by {@link ReconciliationSweep}.
     */
    public Refund compensateLate(UUID paymentId) {
        Claim claim = transaction.execute(status -> {
            PaymentRecord payment = payments.lock(paymentId).orElseThrow();
            RefundRecord refund = refunds.lockByPayment(paymentId).orElseThrow();
            if (!LATE_SUCCESS.equals(refund.reasonCode()) || payment.winner()) {
                throw new IllegalStateException("Payment " + paymentId + " has no late-success refund");
            }
            return new Claim(payment, refund);
        });
        return run(paymentId, claim);
    }

    /** The operation ID of the one refund of a late extra success. */
    public static String lateOperationId(UUID paymentId) {
        return "late-" + paymentId + "-v1";
    }

    private Refund run(UUID paymentId, Claim claim) {
        RefundRecord refund = claim.refund();
        if (refund.status() != Status.PENDING) {
            return view(refund.status(), refund);
        }
        RefundResult result;
        try {
            transaction.executeWithoutResult(status -> refunds.attempted(refund.operationId()));
            result = registry.adapter(claim.payment().gateway()).refund(claim.payment().pspCaptureReference(),
                    "cp-" + refund.operationId(), refund.amountMinor(), refund.currency());
        } catch (PspUnavailable unavailable) {
            log.warn("Refund {} of payment {} not confirmed by PayPal: {}", refund.operationId(), paymentId,
                    unavailable.getMessage());
            return view(Status.PENDING, refund);
        }
        Status next = switch (result.kind()) {
            case COMPLETED -> Status.SUCCEEDED;
            case FAILED -> Status.FAILED;
            case PENDING -> Status.PENDING;
        };
        transaction.executeWithoutResult(status -> refunds.record(refund.operationId(), paymentId, next,
                result.refundReference(), result.failureCode()));
        log.info("Refund {} of payment {}: {}", refund.operationId(), paymentId, next);
        return new Refund(refund.operationId(), paymentId, next.name(),
                result.refundReference() != null ? result.refundReference() : refund.refundReference(),
                result.failureCode());
    }

    private Claim claim(UUID paymentId, RefundRequest request) {
        PaymentRecord payment = payments.lock(paymentId).orElseThrow(PaymentException::notFound);
        if (payment.purpose() != PaymentPurpose.BOOKING || !payment.purposeRefId().equals(request.orderId())) {
            throw PaymentException.notFound(); // never confirm a payment of another order
        }
        if (!payment.winner() || payment.pspCaptureReference() == null) {
            throw new PaymentException(HttpStatus.CONFLICT, "PAYMENT_NOT_REFUNDABLE",
                    "Only the verified payment of this order can be refunded.");
        }
        // The captured USD after a D28 conversion, never the VND quote.
        long captured = payment.gatewayAmountMinor() == null ? payment.chargeAmountMinor()
                : payment.gatewayAmountMinor();
        String currency = payment.gatewayCurrency() == null ? payment.chargeCurrency() : payment.gatewayCurrency();
        if (request.amount().amount() != captured || !currency.equals(request.amount().currency())) {
            throw new PaymentException(HttpStatus.UNPROCESSABLE_ENTITY, "REFUND_AMOUNT_MISMATCH",
                    "A rejected booking is refunded in full: " + captured + " " + currency + ".");
        }
        refunds.insertIfAbsent(request.operationId(), paymentId, request.orderId(), captured, currency,
                request.reasonCode());
        RefundRecord refund = refunds.lockByPayment(paymentId).orElseThrow();
        if (!refund.operationId().equals(request.operationId())) {
            throw new PaymentException(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                    "This payment already has a refund with another operationId.");
        }
        if (payment.status() == PaymentStatus.SUCCEEDED || payment.status() == PaymentStatus.CAPTURED_HELD) {
            // CAPTURED_HELD: an escrow capture is refunded the same way (M2-41, ESCROW.md rule 1).
            refunds.markRefundPending(paymentId);
        }
        return new Claim(payment, refund);
    }

    private static void validate(RefundRequest request) {
        if (request == null || request.operationId() == null || !OPERATION_ID.matcher(request.operationId()).matches()) {
            throw PaymentException.invalid("operationId", "Send a stable operationId of 8–80 characters.");
        }
        if (request.orderId() == null) {
            throw PaymentException.invalid("orderId", "Send the orderId.");
        }
        if (request.amount() == null || request.amount().amount() == null || request.amount().amount() <= 0
                || request.amount().currency() == null) {
            throw PaymentException.invalid("amount", "Send the captured amount and currency.");
        }
        if (request.reasonCode() == null || !REASONS.contains(request.reasonCode())) {
            throw PaymentException.invalid("reasonCode", "Use BOOKING_REJECTED or PMS_CANCELLATION.");
        }
    }

    private static Refund view(Status status, RefundRecord refund) {
        return new Refund(refund.operationId(), refund.paymentId(), status.name(), refund.refundReference(),
                refund.failureCode());
    }
}
