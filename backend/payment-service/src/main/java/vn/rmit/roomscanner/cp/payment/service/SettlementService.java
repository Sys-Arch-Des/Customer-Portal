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
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.AuthorizationResult;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.CaptureResult;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.VoidResult;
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
 *   <li>Only a {@code COMPLETED} capture of the attempt's charge (amount and currency PayPal was asked for, after
 *       any D28 conversion) is {@code SUCCEEDED}. A timeout or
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
    private enum Step {
        DONE, BUSY, CAPTURE, QUERY, QUERY_ORDER,
        /** Escrow: authorize the approved order. */
        AUTHORIZE,
        /** Escrow: capture the authorization. */
        CAPTURE_AUTH,
        /** Escrow: void the uncaptured authorization after the hold ended. */
        VOID,
        /** Escrow: read the order for an authorization whose request got no answer, after the hold ended. */
        FIND_AUTH,
        /** Escrow: read an authorization PayPal showed as pending. */
        QUERY_AUTH
    }

    /** How many PSP steps one {@link #settle} call may chain (authorize, capture, and a read after a void). */
    private static final int MAX_STEPS = 4;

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
            if (current.status() == PaymentStatus.PAYER_ACTION_REQUIRED && current.captureRequestedAt() == null
                    && current.authorizeRequestedAt() == null && current.pspAuthorizationReference() == null) {
                payments.close(current.paymentId(), PaymentStatus.FAILED, FailureCause.PAYER_CANCELLED, null);
                log.info("Payment {} cancelled by the payer on PayPal", current.paymentId());
            }
            return payments.find(found.paymentId()).orElseThrow();
        }));
    }

    /** Moves one attempt as far as PayPal's current answer allows. Safe to call any number of times. */
    public Outcome settle(UUID paymentId) {
        Round round = settleOnce(paymentId);
        for (int step = 1; round.again() && step < MAX_STEPS; step++) {
            // Escrow: PayPal authorized, so the capture (or the void after the hold) follows right away.
            round = settleOnce(paymentId);
        }
        return round.outcome();
    }

    /** One PSP step. {@code again}: the attempt is ready for its next escrow step now. */
    private record Round(Outcome outcome, boolean again) {
    }

    private Round settleOnce(UUID paymentId) {
        Plan plan = transaction.execute(status -> plan(payments.lock(paymentId).orElseThrow()));
        if (plan.step() == Step.DONE) {
            return new Round(new Outcome(payments.find(paymentId).orElseThrow(), true), false);
        }
        if (plan.step() == Step.BUSY) {
            // Another worker holds the capture lease; its answer settles the attempt.
            return new Round(new Outcome(payments.find(paymentId).orElseThrow(), false), false);
        }
        if (plan.payment().escrow()) {
            return escrowStep(paymentId, plan);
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
                        return new Round(new Outcome(expired, true), false);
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
        return new Round(applyCapture(paymentId, result, step, lease), false);
    }

    /**
     * Applies a capture answer and releases this worker's lease in one transaction. On escrow, the capture failure
     * that closes the attempt (an immediate decline, or a pending capture later found declined by a query, webhook or
     * sweep) also voids the authorization, so the buyer's funds are not held twice after a retry.
     */
    private Outcome applyCapture(UUID paymentId, CaptureResult answer, Step applied, UUID lease) {
        PaymentStatus[] before = new PaymentStatus[1];
        PaymentRecord after = transaction.execute(status -> {
            before[0] = payments.lock(paymentId).orElseThrow().status();
            PaymentRecord applied2 = apply(paymentId, answer, applied);
            if (lease != null) {
                payments.releaseCaptureLease(paymentId, lease);
            }
            return applied2;
        });
        if (after.escrow() && answer.kind() == CaptureResult.Kind.FAILED && before[0] != PaymentStatus.FAILED
                && after.status() == PaymentStatus.FAILED && after.pspAuthorizationReference() != null) {
            releaseAfterFailedCapture(paymentId, after);
        }
        return new Outcome(after, answer.kind() != CaptureResult.Kind.UNRESOLVED);
    }

    // ------------------------------------------------------------------ escrow (M2-41)

    private Round escrowStep(UUID paymentId, Plan plan) {
        PaymentRecord payment = plan.payment();
        PspAdapter adapter = registry.adapter(payment.gateway());
        UUID lease = plan.leaseId();
        switch (plan.step()) {
            case AUTHORIZE, FIND_AUTH, QUERY_AUTH -> {
                AuthorizationResult result;
                Step step = plan.step();
                try {
                    try {
                        result = switch (step) {
                            case AUTHORIZE -> adapter.authorize(payment.pspOrderReference(),
                                    "cp-" + paymentId + "-authorize", captureDeadline(payment));
                            case FIND_AUTH -> adapter.findAuthorization(payment.pspOrderReference());
                            default -> adapter.queryAuthorization(payment.pspAuthorizationReference());
                        };
                    } catch (PspAdapter.CaptureDeadlinePassed late) {
                        if (plan.firstCapture()) {
                            // No authorize POST was ever sent: nothing is held for the buyer.
                            PaymentRecord expired = transaction.execute(status -> expireUncaptured(paymentId, lease));
                            if (expired != null) {
                                return new Round(new Outcome(expired, true), false);
                            }
                        }
                        log.warn("Hold ended before the authorize retry for payment {}; reading the order", paymentId);
                        step = Step.FIND_AUTH;
                        result = adapter.findAuthorization(payment.pspOrderReference());
                    }
                } catch (PspUnavailable unavailable) {
                    log.warn("No PayPal answer for payment {} ({}): {}", paymentId, step, unavailable.getMessage());
                    result = null;
                }
                if (result != null && result.kind() == AuthorizationResult.Kind.CAPTURED) {
                    // The authorization was captured already: verify that capture from the order. A read planned
                    // before another worker recorded that capture is stale; it must not touch the settled attempt.
                    AuthorizationResult captured = result;
                    boolean stillOpen = Boolean.TRUE.equals(transaction.execute(status -> {
                        PaymentRecord current = payments.lock(paymentId).orElseThrow();
                        if (!awaitsAuthorization(current)) {
                            if (lease != null) {
                                payments.releaseCaptureLease(paymentId, lease);
                            }
                            return false;
                        }
                        payments.recordAuthorization(paymentId, captured.authorizationReference(), true);
                        return true;
                    }));
                    if (!stillOpen) {
                        log.info("Ignored a stale authorization answer for payment {}: already settled", paymentId);
                        return new Round(new Outcome(payments.find(paymentId).orElseThrow(), true), false);
                    }
                    return new Round(queryOrderAfterCapture(paymentId, payment, lease), false);
                }
                AuthorizationResult answer = result;
                Step applied = step;
                PaymentRecord after = transaction.execute(status -> {
                    PaymentRecord changed = applyAuthorization(paymentId, answer, applied);
                    if (lease != null) {
                        payments.releaseCaptureLease(paymentId, lease);
                    }
                    return changed;
                });
                boolean authorized = answer != null && answer.kind() == AuthorizationResult.Kind.AUTHORIZED
                        && after.status() == PaymentStatus.PAYER_ACTION_REQUIRED
                        && after.pspAuthorizationReference() != null;
                return new Round(new Outcome(after, answer != null), authorized);
            }
            case CAPTURE_AUTH -> {
                CaptureResult result;
                try {
                    result = adapter.captureAuthorization(payment.pspOrderReference(),
                            payment.pspAuthorizationReference(), "cp-" + paymentId + "-capture",
                            payment.chargeAmountMinor(), payment.chargeCurrency(), captureDeadline(payment));
                } catch (PspAdapter.CaptureDeadlinePassed late) {
                    // The hold ended during the OAuth refresh. Voiding is safe whether or not an earlier capture
                    // POST landed: PayPal refuses to void a captured authorization, and CP then reads the order.
                    log.info("Hold ended before the capture of payment {}; voiding its authorization", paymentId);
                    return new Round(voidAuthorization(paymentId, payment, lease), false);
                } catch (PspUnavailable unavailable) {
                    log.warn("No PayPal answer for payment {} (CAPTURE_AUTH): {}", paymentId,
                            unavailable.getMessage());
                    result = CaptureResult.unresolved(null);
                }
                if (result.kind() == CaptureResult.Kind.NOT_APPROVED) {
                    // An authorized order is never "not approved" again; keep it for reconciliation.
                    result = CaptureResult.unresolved(result.captureReference());
                }
                return new Round(applyCapture(paymentId, result, Step.CAPTURE_AUTH, lease), false);
            }
            case VOID -> {
                return new Round(voidAuthorization(paymentId, payment, lease), false);
            }
            default -> {
                // QUERY of a known capture: the same read as pay-now.
                CaptureResult result;
                try {
                    result = adapter.queryCapture(payment.pspCaptureReference());
                } catch (PspUnavailable unavailable) {
                    log.warn("No PayPal answer for payment {} (QUERY): {}", paymentId, unavailable.getMessage());
                    result = CaptureResult.unresolved(null);
                }
                return new Round(applyCapture(paymentId, result, Step.QUERY, lease), false);
            }
        }
    }

    /**
     * Voids the authorization after the hold ended. {@code VOIDED}: no money moved, the attempt is {@code EXPIRED}.
     * {@code CAPTURED}: PayPal captured it before the void, so the capture is read from the order and verified.
     */
    private Outcome voidAuthorization(UUID paymentId, PaymentRecord payment, UUID lease) {
        VoidResult result;
        try {
            result = registry.adapter(payment.gateway()).voidAuthorization(payment.pspAuthorizationReference(),
                    "cp-" + paymentId + "-void");
        } catch (PspUnavailable unavailable) {
            log.warn("No PayPal answer to the void for payment {}: {}", paymentId, unavailable.getMessage());
            PaymentRecord after = transaction.execute(status -> {
                PaymentRecord current = payments.lock(paymentId).orElseThrow();
                if (current.status() == PaymentStatus.PAYER_ACTION_REQUIRED) {
                    // Kept open for the reconciliation sweep, which asks for the void again.
                    payments.unknown(paymentId, FailureCause.HOLD_ENDED_BEFORE_CAPTURE, null);
                }
                if (lease != null) {
                    payments.releaseCaptureLease(paymentId, lease);
                }
                return payments.find(paymentId).orElseThrow();
            });
            return new Outcome(after, false);
        }
        if (result.kind() == VoidResult.Kind.CAPTURED) {
            log.warn("PayPal refused to void payment {}: the authorization was captured; reading the order",
                    paymentId);
            return queryOrderAfterCapture(paymentId, payment, lease);
        }
        PaymentRecord after = transaction.execute(status -> {
            PaymentRecord found = payments.find(paymentId).orElseThrow();
            payments.lockOrder(found.purpose(), found.purposeRefId());
            PaymentRecord current = payments.lock(paymentId).orElseThrow();
            move(current, PaymentStatus.EXPIRED, () -> payments.close(paymentId, PaymentStatus.EXPIRED,
                    FailureCause.HOLD_ENDED_AUTHORIZATION_VOIDED, null));
            if (lease != null) {
                payments.releaseCaptureLease(paymentId, lease);
            }
            return payments.find(paymentId).orElseThrow();
        });
        log.info("Payment {}: hold ended after authorization; authorization voided, attempt {}", paymentId,
                after.status());
        return new Outcome(after, true);
    }

    /** Reads the order for the capture of an authorization PayPal says was captured, and verifies it. */
    private Outcome queryOrderAfterCapture(UUID paymentId, PaymentRecord payment, UUID lease) {
        CaptureResult result;
        try {
            result = registry.adapter(payment.gateway()).queryOrder(payment.pspOrderReference());
        } catch (PspUnavailable unavailable) {
            result = CaptureResult.unresolved(null);
        }
        if (result.kind() == CaptureResult.Kind.NOT_APPROVED) {
            // Captured according to PayPal, but the order does not show the capture yet.
            result = CaptureResult.unresolved(null);
        }
        CaptureResult answer = result;
        PaymentRecord after = transaction.execute(status -> {
            PaymentRecord applied = apply(paymentId, answer, Step.QUERY_ORDER);
            if (answer.kind() == CaptureResult.Kind.UNRESOLVED && applied.status().open()) {
                payments.unknown(paymentId, FailureCause.HOLD_ENDED_BEFORE_CAPTURE, null);
                applied = payments.find(paymentId).orElseThrow();
            }
            if (lease != null) {
                payments.releaseCaptureLease(paymentId, lease);
            }
            return applied;
        });
        return new Outcome(after, answer.kind() != CaptureResult.Kind.UNRESOLVED);
    }

    /**
     * PayPal declined the capture: nothing was taken. The authorization is voided as a courtesy so the buyer's funds
     * are not held until it expires; any answer is only logged, because the attempt is already final.
     */
    private void releaseAfterFailedCapture(UUID paymentId, PaymentRecord payment) {
        try {
            VoidResult released = registry.adapter(payment.gateway()).voidAuthorization(
                    payment.pspAuthorizationReference(), "cp-" + paymentId + "-void");
            log.info("Payment {}: authorization after the declined capture is {}", paymentId, released.kind());
        } catch (RuntimeException unavailable) {
            log.warn("Payment {}: authorization after the declined capture not voided: {}", paymentId,
                    unavailable.getMessage());
        }
    }

    /** Applies an authorize or authorization read. {@code result} null means PayPal gave no answer. */
    private PaymentRecord applyAuthorization(UUID paymentId, AuthorizationResult result, Step step) {
        PaymentRecord payment = payments.lock(paymentId).orElseThrow();
        PaymentStatus from = payment.status();
        if (!awaitsAuthorization(payment)) {
            // Settled, or a capture is already pending or known: an authorization answer can no longer change it.
            return payment;
        }
        if (result == null) {
            if (step == Step.AUTHORIZE && from == PaymentStatus.PAYER_ACTION_REQUIRED) {
                // The authorize POST may have reached PayPal: never expired by the clock, read again later.
                payments.unknown(paymentId, null, null);
            }
            return payments.find(paymentId).orElseThrow();
        }
        if (result.payerReference() != null) {
            payments.recordPayer(paymentId, result.payerReference());
        }
        switch (result.kind()) {
            case AUTHORIZED -> payments.recordAuthorization(paymentId, result.authorizationReference(), true);
            case PENDING -> payments.recordAuthorization(paymentId, result.authorizationReference(), false);
            case FAILED -> move(payment, PaymentStatus.FAILED, () -> payments.close(paymentId, PaymentStatus.FAILED,
                    result.cause() == null ? FailureCause.AUTHORIZATION_DENIED : result.cause(), null));
            case CLOSED -> {
                // Voided or expired at PayPal: nothing can be captured, and nothing was.
                boolean holdEnded = !clock.instant().isBefore(captureDeadline(payment));
                PaymentStatus next = holdEnded ? PaymentStatus.EXPIRED : PaymentStatus.FAILED;
                move(payment, next, () -> payments.close(paymentId, next, holdEnded
                        ? FailureCause.HOLD_ENDED_AUTHORIZATION_VOIDED : FailureCause.paypal("AUTHORIZATION_VOIDED"),
                        null));
            }
            case NOT_APPROVED -> {
                if (step == Step.FIND_AUTH) {
                    // After the hold, the order shows no authorization: nothing is held and CP never authorizes now.
                    move(payment, PaymentStatus.EXPIRED, () -> payments.close(paymentId, PaymentStatus.EXPIRED,
                            FailureCause.CHECKOUT_EXPIRED, null));
                } else {
                    payments.awaitApproval(paymentId);
                }
            }
            case CAPTURED -> {
                // handled by the caller before this transaction
            }
        }
        return payments.find(paymentId).orElseThrow();
    }

    /**
     * True while an escrow attempt still waits for its authorization outcome: open, not the winner, and without a
     * capture. Answers from an authorize or an authorization read are applied only then (review of #139, P0).
     */
    private static boolean awaitsAuthorization(PaymentRecord payment) {
        return (payment.status() == PaymentStatus.PAYER_ACTION_REQUIRED
                || payment.status() == PaymentStatus.UNKNOWN_REQUIRES_RECONCILIATION)
                && !payment.winner() && payment.pspCaptureReference() == null;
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
        if (payment.escrow()) {
            return planEscrow(payment, noCaptureWindow);
        }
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
        return leased(Step.CAPTURE, payment, firstCapture);
    }

    /** Authorize, capture and void all need the attempt's capture lease (M2-41). */
    private Plan leased(Step step, PaymentRecord payment, boolean first) {
        UUID lease = UUID.randomUUID();
        if (!payments.takeCaptureLease(payment.paymentId(), lease, captureLease)) {
            return new Plan(Step.BUSY, payment, false, null);
        }
        return new Plan(step, payment, first, lease);
    }

    /**
     * Escrow (M2-41). Authorize and capture are sent only inside the capture window; after it, CP only reads PayPal
     * or voids the authorization, and never authorizes for the first time.
     */
    private Plan planEscrow(PaymentRecord payment, boolean noCaptureWindow) {
        UUID id = payment.paymentId();
        boolean authorized = payment.pspAuthorizationReference() != null;
        switch (payment.status()) {
            case PAYER_ACTION_REQUIRED -> {
                if (!authorized) {
                    if (payment.authorizeRequestedAt() == null) {
                        if (noCaptureWindow) {
                            // Nothing was authorized, so nothing is held for the buyer.
                            payments.close(id, PaymentStatus.EXPIRED, FailureCause.CHECKOUT_EXPIRED, null);
                            return new Plan(Step.DONE, payment, false, null);
                        }
                        payments.markAuthorizeRequested(id);
                        return leased(Step.AUTHORIZE, payment, true);
                    }
                    // An authorize was requested but its answer was lost (crash after the mark).
                    return noCaptureWindow ? new Plan(Step.FIND_AUTH, payment, false, null)
                            : leased(Step.AUTHORIZE, payment, false);
                }
                if (noCaptureWindow) {
                    return leased(Step.VOID, payment, false);
                }
                if (payment.captureRequestedAt() == null) {
                    payments.markCaptureRequested(id);
                    return leased(Step.CAPTURE_AUTH, payment, true);
                }
                return leased(Step.CAPTURE_AUTH, payment, false);
            }
            case UNKNOWN_REQUIRES_RECONCILIATION -> {
                if (payment.pspCaptureReference() != null) {
                    return new Plan(Step.QUERY, payment, false, null);
                }
                if (!authorized) {
                    // The authorize answer was lost: repeat it inside the window, only read the order after it.
                    return noCaptureWindow ? new Plan(Step.FIND_AUTH, payment, false, null)
                            : leased(Step.AUTHORIZE, payment, false);
                }
                if (payment.authorizedAt() == null) {
                    return new Plan(Step.QUERY_AUTH, payment, false, null);
                }
                if (noCaptureWindow) {
                    return leased(Step.VOID, payment, false);
                }
                if (payment.captureRequestedAt() == null) {
                    payments.markCaptureRequested(id);
                    return leased(Step.CAPTURE_AUTH, payment, true);
                }
                return leased(Step.CAPTURE_AUTH, payment, false);
            }
            case PAYMENT_PENDING -> {
                return new Plan(Step.QUERY, payment, false, null);
            }
            default -> {
                return new Plan(Step.DONE, payment, false, null);
            }
        }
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
                        payment.chargeAmountMinor(), payment.chargeCurrency());
                return LateCapture.AMOUNT_MISMATCH;
            }
            log.error("PayPal confirmed capture {} for payment {}, which CP had closed as {}; recording it",
                    result.captureReference(), paymentId, payment.status());
            record(payment, result);
            return LateCapture.RECORDED;
        });
    }

    private static boolean sameMoney(PaymentRecord payment, CaptureResult result) {
        return result.amountMinor() != null && result.amountMinor() == payment.chargeAmountMinor()
                && payment.chargeCurrency().equals(result.currency());
    }

    private void completed(PaymentRecord payment, CaptureResult result) {
        if (!sameMoney(payment, result)) {
            log.error("Payment {} captured {} {} but expected {} {}; kept for reconciliation", payment.paymentId(),
                    result.amountMinor(), result.currency(), payment.chargeAmountMinor(), payment.chargeCurrency());
            payments.unknown(payment.paymentId(), FailureCause.AMOUNT_MISMATCH, result.captureReference());
            return;
        }
        if (payment.winner()) {
            // Reapplying this payment's own winning capture changes nothing: no second event, never a refund.
            log.info("Payment {} already won order {}; capture answer ignored", payment.paymentId(),
                    payment.purposeRefId());
            return;
        }
        PaymentStatus paid = payment.escrow() ? PaymentStatus.CAPTURED_HELD : PaymentStatus.SUCCEEDED;
        if (!payment.status().canMoveTo(paid)) {
            log.warn("Ignored {} → {} for payment {}", payment.status(), paid, payment.paymentId());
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
        // Escrow funds stay in the platform account until the provider confirms (ESCROW.md rules 5 and 6).
        PaymentStatus paid = payment.escrow() ? PaymentStatus.CAPTURED_HELD : PaymentStatus.SUCCEEDED;
        payments.succeed(payment.paymentId(), paid, result.captureReference(), result.amountMinor(),
                result.currency(), result.capturedAt(), winner, note);
        if (winner) {
            PaymentEvents.Money amount = new PaymentEvents.Money(payment.amountMinor(), payment.currency());
            PaymentEvents.Succeeded event = new PaymentEvents.Succeeded(payment.paymentId(), payment.purpose().name(),
                    payment.purposeRefId(), payment.customerId(), payment.gateway(), paid.name(),
                    amount, new PaymentEvents.Money(result.amountMinor(), result.currency()),
                    result.captureReference(), payment.purposeRefId().toString(), result.capturedAt(),
                    payment.fxRate(), payment.fxQuoteId());
            outbox.enqueue(PaymentEvents.TOPIC, payment.purposeRefId().toString(),
                    KafkaEnvelope.event(PaymentEvents.SUCCEEDED, payment.paymentId().toString(), event));
            log.info("Payment {} {} and won order {}", payment.paymentId(), paid, payment.purposeRefId());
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
