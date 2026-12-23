package vn.rmit.roomscanner.cp.payment.service;

import java.time.Clock;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import vn.rmit.roomscanner.cp.payment.config.ReconciliationProperties;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository;
import vn.rmit.roomscanner.cp.payment.repository.RefundRepository;

/**
 * Asks PayPal again about money whose outcome is still open (M2-31, D19), so it settles even when no buyer return
 * or webhook arrives:
 *
 * <ul>
 *   <li>attempts in {@code PAYMENT_PENDING} or {@code UNKNOWN_REQUIRES_RECONCILIATION}, and capture requests left
 *       by a worker that crashed, go through {@link SettlementService#settle}, which only reads PayPal or repeats
 *       the same capture request ID. A capture that lands after the hold ended is verified and handed to Booking
 *       like any winner, so PP decides and Booking refunds after a definitive rejection (D20);</li>
 *   <li>the one refund of each late extra success goes through {@link RefundService#compensateLate};</li>
 *   <li>PP-09 operations still {@code PENDING} or {@code UNKNOWN_REQUIRES_RECONCILIATION} go through
 *       {@link PaymentOperationService#process} (M2-40): a binding that had not arrived is asked from Booking again,
 *       a refund repeats its request ID, a payout reads its batch or repeats its {@code sender_batch_id}.</li>
 * </ul>
 *
 * Each item waits {@code backoff}, doubled after every answer that settles nothing, up to {@code max-backoff}.
 */
@Component
public class ReconciliationSweep {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationSweep.class);

    private final PaymentRepository payments;
    private final RefundRepository refunds;
    private final SettlementService settlement;
    private final RefundService refundService;
    private final PaymentOperationService operations;
    private final TransactionTemplate transaction;
    private final ReconciliationProperties properties;
    private final Clock clock;

    public ReconciliationSweep(PaymentRepository payments, RefundRepository refunds, SettlementService settlement,
                               RefundService refundService, PaymentOperationService operations,
                               TransactionTemplate transaction, ReconciliationProperties properties, Clock clock) {
        this.payments = payments;
        this.refunds = refunds;
        this.settlement = settlement;
        this.refundService = refundService;
        this.operations = operations;
        this.transaction = transaction;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${cp.payment.reconciliation.interval:15s}",
            initialDelayString = "${cp.payment.reconciliation.interval:15s}")
    void run() {
        try {
            reconcileAttempts();
            compensateLateSuccesses();
            reconcileOperations();
        } catch (RuntimeException failure) {
            log.warn("Payment reconciliation run failed: {}", failure.getMessage());
        }
    }

    /** Returns how many attempts were settled in this run. */
    public int reconcileAttempts() {
        Instant now = clock.instant();
        int settled = 0;
        for (var paymentId : payments.dueForReconciliation(now, now.minus(properties.backoff()), properties.batch())) {
            SettlementService.Outcome outcome;
            try {
                outcome = settlement.settle(paymentId);
            } catch (RuntimeException failure) {
                log.warn("Reconciliation of payment {} failed: {}", paymentId, failure.getMessage());
                transaction.executeWithoutResult(status -> payments.scheduleReconcile(paymentId,
                        properties.backoff(), properties.maxBackoff()));
                continue;
            }
            if (outcome.payment().status().open()) {
                transaction.executeWithoutResult(status -> payments.scheduleReconcile(paymentId,
                        properties.backoff(), properties.maxBackoff()));
            } else {
                settled++;
                log.info("Reconciled payment {}: {}", paymentId, outcome.payment().status());
            }
        }
        return settled;
    }

    /** Returns how many PP-09 operations reached a final status in this run (each wrote its one CP-05). */
    public int reconcileOperations() {
        return operations.reconcileDue();
    }

    /** Returns how many late-success refunds PayPal answered definitively in this run. */
    public int compensateLateSuccesses() {
        int done = 0;
        for (RefundRepository.RefundRecord refund : refunds.dueLate(properties.backoff(), properties.maxBackoff(),
                properties.batch())) {
            try {
                if (!"PENDING".equals(refundService.compensateLate(refund.paymentId()).status())) {
                    done++;
                }
            } catch (RuntimeException failure) {
                log.warn("Refund {} of payment {} failed: {}", refund.operationId(), refund.paymentId(),
                        failure.getMessage());
            }
        }
        return done;
    }
}
