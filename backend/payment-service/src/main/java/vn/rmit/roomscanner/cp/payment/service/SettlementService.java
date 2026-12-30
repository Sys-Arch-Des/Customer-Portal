package vn.rmit.roomscanner.cp.payment.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxWriter;
import vn.rmit.roomscanner.cp.payment.config.PaymentProperties;
import vn.rmit.roomscanner.cp.payment.domain.FailureCause;
import vn.rmit.roomscanner.cp.payment.domain.PaymentStatus;
import vn.rmit.roomscanner.cp.payment.messaging.PaymentEvents;
import vn.rmit.roomscanner.cp.payment.psp.AdapterRegistry;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.CaptureResult;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.PspUnavailable;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository.PaymentRecord;
import vn.rmit.roomscanner.cp.payment.repository.RefundRepository;

/**
 * Turns buyer approval into a verified result. The PayPal return, the cancel link and verified webhooks all end
 * here, so they cannot disagree:
 *
 * <ul>
 *   <li>CP captures only an approved order, only before {@code payBy}, and always with the same
 *       {@code PayPal-Request-Id}. Concurrent triggers therefore capture once.</li>
 *   <li>Only a {@code COMPLETED} capture with the expected amount and currency is {@code SUCCEEDED}. A timeout or
 *       5xx leaves {@code UNKNOWN_REQUIRES_RECONCILIATION}; it is never read as success or failure.</li>
 *   <li>The first success of an order is its winner. Payment queues {@code payment.attempt.succeeded} in the same
 *       transaction, so Booking learns of it exactly once even after a crash.</li>
 *   <li>Any later verified success of the same order is recorded as {@code LATE_SUCCESS_REQUIRES_COMPENSATION}
 *       and gets its one refund in the same transaction; it never reaches Booking, so it never causes a second
 *       PP-04 (contract §8.4, D5b, M2-31).</li>
 *   <li>A charge PayPal confirms for an attempt CP had closed ({@code FAILED}/{@code EXPIRED}) is recorded by the
 *       same rules, never ignored ({@link #recordLateCapture}).</li>
 * </ul>
 */
@Service
public class SettlementService {

    private static final Logger log = LoggerFactory.getLogger(SettlementService.class);

    /** What a trigger achieved. {@code resolved} is false when PayPal gave no answer and a retry should follow. */
    public record Outcome(PaymentRecord payment, boolean resolved) {
    }

    /**
     * {@code CAPTURE} sends the capture POST, {@code QUERY} reads a known capture, and {@code QUERY_ORDER} reads the
     * PayPal order when a capture POST might be needed but the hold has ended: CP then only verifies a charge that
     * already happened and never sends a first capture.
     */
    private enum Step { DONE, BUSY, CAPTURE, QUERY, QUERY_ORDER }

    private final PaymentRepository payments;
    private final RefundRepository refunds;
    private final AdapterRegistry registry;
    private final OutboxWriter outbox;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final Duration captureMargin;
    private final Duration captureLease;

    public SettlementService(PaymentRepository payments, RefundRepository refunds, AdapterRegistry registry,
                             OutboxWriter outbox, TransactionTemplate transaction, Clock clock,
                             PaymentProperties properties) {
        this.refunds = refunds;
        this.captureMargin = properties.captureMargin();
        this.captureLease = properties.captureLease();
        this.payments = payments;
        this.registry = registry;
        this.outbox = outbox;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** The buyer came back from PayPal ({@code token} is the PayPal order ID). */
    public Optional<Outcome> onApproval(String gateway, String orderReference) {
        return payments.findByOrderReference(gateway, orderReference).map(found -> settle(found.paymentId()));
    }

    public Optional<PaymentRecord> find(String gateway, String orderReference) {
        return payments.findByOrderReference(gateway, orderReference);
    }

    /**
     * The buyer cancelled on PayPal. Only an attempt CP has not started to capture is closed; nothing was charged,
     * and the customer may start a new attempt (HTTP-30).
     */
    public Optional<PaymentRecord> onCancel(String gateway, String orderReference) {
        return payments.findByOrderReference(gateway, orderReference).map(found -> transaction.execute(status -> {
            PaymentRecord current = payments.lock(found.paymentId()).orElseThrow();
            if (current.status() == PaymentStatus.PAYER_ACTION_REQUIRED && current.captureRequestedAt() == null) {
                payments.close(current.paymentId(), PaymentStatus.FAILED, FailureCause.PAYER_CANCELLED, null);
                log.info("Payment {} cancelled by the payer on PayPal", current.paymentId());
            }
            return payments.find(found.paymentId()).orElseThrow();
        }));
    }

    /** Moves one attempt as far as PayPal's current answer allows. Safe to call any number of times. */
    public Outcome settle(UUID paymentId) {
        Plan plan = transaction.execute(status -> plan(payments.lock(paymentId).orElseThrow()));
        if (plan.step() == Step.DONE) {
            return new Outcome(payments.find(paymentId).orElseThrow(), true);
        }
        if (plan.step() == Step.BUSY) {
            // Another worker holds the capture lease; its answer settles the attempt.
            return new Outcome(payments.find(paymentId).orElseThrow(), false);
        }
        UUID lease = plan.leaseId();
        PspAdapter adapter = registry.adapter(plan.payment().gateway());
        Step step = plan.step();
        CaptureResult result;
        try {
            try {
                result = switch (step) {
                    case CAPTURE -> adapter.capture(plan.payment().pspOrderReference(), "cp-" + paymentId + "-capture",
                            captureDeadline(plan.payment()));
                    case QUERY_ORDER -> adapter.queryOrder(plan.payment().pspOrderReference());
                    default -> adapter.queryCapture(plan.payment().pspCaptureReference());
                };
            } catch (PspAdapter.CaptureDeadlinePassed late) {
                if (plan.firstCapture()) {
                    // No capture POST was ever sent for this attempt: nothing can have been charged.
                    PaymentRecord expired = transaction.execute(status -> expireUncaptured(paymentId, lease));
                    if (expired != null) {
                        return new Outcome(expired, true);
                    }
                }
                // An earlier POST may have reached PayPal: only read the order.
                log.warn("Hold ended before the capture retry for payment {}; reading the order", paymentId);
                step = Step.QUERY_ORDER;
                result = adapter.queryOrder(plan.payment().pspOrderReference());
            }
        } catch (PspUnavailable unavailable) {
            log.warn("No PayPal answer for payment {} ({}): {}", paymentId, step, unavailable.getMessage());
            result = CaptureResult.unresolved(null);
        }
        CaptureResult answer = result;
        Step applied = step;
        PaymentRecord after = transaction.execute(status -> {
            PaymentRecord applied2 = apply(paymentId, answer, applied);
            if (lease != null) {
                payments.releaseCaptureLease(paymentId, lease);
            }
            return applied2;
        });
        return new Outcome(after, answer.kind() != CaptureResult.Kind.UNRESOLVED);
    }

    /** Closes unapproved attempts whose hold ended. Nothing was captured for them, so nothing moved. */
    public int expireUnapproved() {
        int closed = transaction.execute(status ->
                payments.expireUnapproved(clock.instant(), FailureCause.CHECKOUT_EXPIRED).size());
        if (closed > 0) {
            log.info("Expired {} unapproved payment attempts", closed);
        }
        return closed;
    }

    /** The last instant a capture POST may be sent: {@code payBy} minus the network margin. */
    private Instant captureDeadline(PaymentRecord payment) {
        return payment.payBy().minus(captureMargin);
    }

    /**
     * First capture of this attempt was never sent because the hold ended during the OAuth refresh. It expires only
     * while this worker still holds the capture lease, so no other worker can have sent a capture. Returns null
     * when the lease was lost: the caller then reads the order instead.
     */
    private PaymentRecord expireUncaptured(UUID paymentId, UUID lease) {
        PaymentRecord payment = payments.lock(paymentId).orElseThrow();
        if (!lease.equals(payment.captureLeaseId())) {
            return null;
        }
        if (payment.status() == PaymentStatus.PAYER_ACTION_REQUIRED) {
            payments.close(paymentId, PaymentStatus.EXPIRED, FailureCause.CHECKOUT_EXPIRED, null);
            log.info("Payment {} expired before its capture could be sent", paymentId);
        }
        payments.releaseCaptureLease(paymentId, lease);
        return payments.find(paymentId).orElseThrow();
    }

    private Plan plan(PaymentRecord payment) {
        Instant now = clock.instant();
        boolean holdEnded = !now.isBefore(payment.payBy());
        // A capture POST also needs the network margin; inside it only a read is allowed.
        boolean noCaptureWindow = !now.isBefore(captureDeadline(payment));
        switch (payment.status()) {
            case PAYER_ACTION_REQUIRED -> {
                if (payment.captureRequestedAt() == null) {
                    if (holdEnded || noCaptureWindow) {
                        // No capture POST was ever sent, so nothing was charged.
                        payments.close(payment.paymentId(), PaymentStatus.EXPIRED, FailureCause.CHECKOUT_EXPIRED,
                                null);
                        return new Plan(Step.DONE, payment, false, null);
                    }
                    payments.markCaptureRequested(payment.paymentId());
                    return capture(payment, true);
                }
                // A capture was requested but may never have been sent (crash after the mark).
                return noCaptureWindow ? new Plan(Step.QUERY_ORDER, payment, false, null) : capture(payment, false);
            }
            // A capture was sent but its answer is unknown. Before the deadline the same request ID returns PayPal's
            // first answer; after it CP only reads the order, because PayPal may never have received that request.
            case UNKNOWN_REQUIRES_RECONCILIATION -> {
                if (payment.pspCaptureReference() != null) {
                    return new Plan(Step.QUERY, payment, false, null);
                }
                return noCaptureWindow ? new Plan(Step.QUERY_ORDER, payment, false, null) : capture(payment, false);
            }
            case PAYMENT_PENDING -> {
                return new Plan(Step.QUERY, payment, false, null);
            }
            default -> {
                return new Plan(Step.DONE, payment, false, null);
            }
        }
    }

    /** A capture step needs the attempt's lease; without it another worker is sending, so this one waits. */
    private Plan capture(PaymentRecord payment, boolean firstCapture) {
        UUID lease = UUID.randomUUID();
        if (!payments.takeCaptureLease(payment.paymentId(), lease, captureLease)) {
            return new Plan(Step.BUSY, payment, false, null);
        }
        return new Plan(Step.CAPTURE, payment, firstCapture, lease);
    }

    /**
     * {@code firstCapture}: this plan set {@code capture_requested_at}, so no capture POST was ever sent before.
     * {@code leaseId}: the capture lease this worker holds for a {@code CAPTURE} step, otherwise null.
     */
    private record Plan(Step step, PaymentRecord payment, boolean firstCapture, UUID leaseId) {
    }

    private PaymentRecord apply(UUID paymentId, CaptureResult result, Step step) {
        PaymentRecord found = payments.find(paymentId).orElseThrow();
        // Same order lock as CheckoutService.claim, so a new attempt never slips past a winner being recorded.
        payments.lockOrder(found.purpose(), found.purposeRefId());
        PaymentRecord payment = payments.lock(paymentId).orElseThrow();
        if (result.payerReference() != null) {
            // The payer of the order, for a later RETURN_PAYOUT to the customer (M2-40, contract §8.8 R4).
            payments.recordPayer(paymentId, result.payerReference());
        }
        PaymentStatus from = payment.status();
        if (!from.open()) {
            return payment;
        }
        switch (result.kind()) {
            case COMPLETED -> completed(payment, result);
            case PENDING -> {
                if (from != PaymentStatus.PAYMENT_PENDING) {
                    payments.pending(paymentId, PaymentStatus.PAYMENT_PENDING, result.captureReference());
                }
            }
            case FAILED -> move(payment, PaymentStatus.FAILED,
                    () -> payments.close(paymentId, PaymentStatus.FAILED, result.cause(), result.captureReference()));
            case NOT_APPROVED -> {
                if (step == Step.QUERY_ORDER) {
                    // No capture on the order, but an earlier capture POST may still land: never expire it here.
                    payments.unknown(paymentId, FailureCause.HOLD_ENDED_BEFORE_CAPTURE, null);
                } else if (from == PaymentStatus.PAYER_ACTION_REQUIRED
                        || from == PaymentStatus.UNKNOWN_REQUIRES_RECONCILIATION) {
                    payments.awaitApproval(paymentId);
                }
            }
            case UNRESOLVED -> {
                if (from == PaymentStatus.PAYER_ACTION_REQUIRED) {
                    payments.unknown(paymentId, null, result.captureReference());
                }
            }
        }
        return payments.find(paymentId).orElseThrow();
    }

    /** What {@link #recordLateCapture} did. */
    public enum LateCapture {
        /** The charge is stored: as the winner, or as a late success with its one refund queued. */
        RECORDED,
        /** The attempt is no longer {@code FAILED}/{@code EXPIRED}: an earlier delivery recorded this charge. */
        ALREADY_RECORDED,
        /** PayPal shows another amount or currency; nothing changed and a person must look. */
        AMOUNT_MISMATCH
    }

    /**
     * Records a charge PayPal confirmed for an attempt CP closed as {@code FAILED} or {@code EXPIRED} (contract §8.4
     * "Late/duplicate successful callback"). The caller has read {@code result} from PayPal for this attempt's own
     * PayPal order; the webhook body is never trusted. Under the same order lock as any other success:
     *
     * <ul>
     *   <li>another attempt already won (rule 2): stored {@code SUCCEEDED}, not the winner, failure code
     *       {@code LATE_SUCCESS_REQUIRES_COMPENSATION}, its one refund {@code late-<paymentId>-v1} queued and the
     *       attempt {@code REFUND_PENDING}. Booking never hears of it.</li>
     *   <li>no attempt won yet (rules 1 and 3): it wins like any verified success. Booking then sends the one
     *       PP-04: PP accepts while the hold is valid, or answers {@code REJECTED / QUOTE_EXPIRED} after it, and only
     *       then Booking refunds. Payment cannot see the hold or PP-04, so it never refunds on its own here.</li>
     * </ul>
     *
     * Safe to call again: once recorded, the attempt is no longer closed and the call changes nothing.
     */
    public LateCapture recordLateCapture(UUID paymentId, CaptureResult result) {
        return transaction.execute(status -> {
            PaymentRecord found = payments.find(paymentId).orElseThrow();
            payments.lockOrder(found.purpose(), found.purposeRefId());
            PaymentRecord payment = payments.lock(paymentId).orElseThrow();
            if (!payment.status().acceptsVerifiedLateCapture()) {
                return LateCapture.ALREADY_RECORDED;
            }
            if (!sameMoney(payment, result)) {
                log.error("PayPal shows capture {} of closed payment {} as {} {}, expected {} {}; left for a manual "
                                + "check", result.captureReference(), paymentId, result.amountMinor(), result.currency(),
                        payment.amountMinor(), payment.currency());
                return LateCapture.AMOUNT_MISMATCH;
            }
            log.error("PayPal confirmed capture {} for payment {}, which CP had closed as {}; recording it",
                    result.captureReference(), paymentId, payment.status());
            record(payment, result);
            return LateCapture.RECORDED;
        });
    }

    private static boolean sameMoney(PaymentRecord payment, CaptureResult result) {
        return result.amountMinor() != null && result.amountMinor() == payment.amountMinor()
                && payment.currency().equals(result.currency());
    }

    private void completed(PaymentRecord payment, CaptureResult result) {
        if (!sameMoney(payment, result)) {
            log.error("Payment {} captured {} {} but expected {} {}; kept for reconciliation", payment.paymentId(),
                    result.amountMinor(), result.currency(), payment.amountMinor(), payment.currency());
            payments.unknown(payment.paymentId(), FailureCause.AMOUNT_MISMATCH, result.captureReference());
            return;
        }
        if (!payment.status().canMoveTo(PaymentStatus.SUCCEEDED)) {
            log.warn("Ignored {} → {} for payment {}", payment.status(), PaymentStatus.SUCCEEDED, payment.paymentId());
            return;
        }
        record(payment, result);
    }

    /** Stores a verified, correctly priced charge. The caller holds the order lock and the attempt's row lock. */
    private void record(PaymentRecord payment, CaptureResult result) {
        boolean winner = !payments.hasWinner(payment.purpose(), payment.purposeRefId());
        // A second verified charge for the same order never becomes the winner; it is returned once (D5b).
        FailureCause note = winner ? null : new FailureCause(RefundService.LATE_SUCCESS,
                "This payment was taken after another payment for the same booking. It will be returned.");
        payments.succeed(payment.paymentId(), result.captureReference(), result.amountMinor(), result.currency(),
                result.capturedAt(), winner, note);
        if (winner) {
            PaymentEvents.Money amount = new PaymentEvents.Money(payment.amountMinor(), payment.currency());
            PaymentEvents.Succeeded event = new PaymentEvents.Succeeded(payment.paymentId(), payment.purpose().name(),
                    payment.purposeRefId(), payment.customerId(), payment.gateway(), PaymentStatus.SUCCEEDED.name(),
                    amount, new PaymentEvents.Money(result.amountMinor(), result.currency()),
                    result.captureReference(), payment.purposeRefId().toString(), result.capturedAt());
            outbox.enqueue(PaymentEvents.TOPIC, payment.purposeRefId().toString(),
                    KafkaEnvelope.event(PaymentEvents.SUCCEEDED, payment.paymentId().toString(), event));
            log.info("Payment {} succeeded and won order {}", payment.paymentId(), payment.purposeRefId());
        } else {
            // The charge is verified (a COMPLETED capture with the expected amount), so its refund starts now, in
            // this transaction: one operation ID per charge, sent to PayPal by ReconciliationSweep.
            refunds.insertIfAbsent(RefundService.lateOperationId(payment.paymentId()), payment.paymentId(),
                    payment.purposeRefId(), result.amountMinor(), result.currency(), RefundService.LATE_SUCCESS);
            refunds.markRefundPending(payment.paymentId());
            log.error("Payment {} succeeded after order {} already had a winner; refund {} queued",
                    payment.paymentId(), payment.purposeRefId(), RefundService.lateOperationId(payment.paymentId()));
        }
    }

    private static void move(PaymentRecord payment, PaymentStatus next, Runnable write) {
        if (!payment.status().canMoveTo(next)) {
            log.warn("Ignored {} → {} for payment {}", payment.status(), next, payment.paymentId());
            return;
        }
        write.run();
    }
}
