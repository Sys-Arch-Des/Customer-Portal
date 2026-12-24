package vn.rmit.roomscanner.cp.booking.service;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import vn.rmit.roomscanner.cp.booking.config.BookingProperties;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.Money;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository.PaidOrder;
import vn.rmit.roomscanner.cp.booking.service.PaymentRefunds.RefundOutcome;

/**
 * The one refund after PP definitively rejected a paid order (contract §8.6). It is queued only by a stored
 * rejection from PP-04 or PP-06b, never by a timeout or {@code UNKNOWN}. Every call uses the order's fixed
 * {@code refund-<orderId>-v1}, so Payment and PayPal see one operation however often it is retried.
 */
@Service
public class CompensationService {

    private static final Logger log = LoggerFactory.getLogger(CompensationService.class);

    private final PaidOrderRepository orders;
    private final PaymentRefunds refunds;
    private final TransactionTemplate transaction;
    private final BookingProperties properties;

    public CompensationService(PaidOrderRepository orders, PaymentRefunds refunds, TransactionTemplate transaction,
                               BookingProperties properties) {
        this.orders = orders;
        this.refunds = refunds;
        this.transaction = transaction;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${cp.booking.compensation.check-interval:2s}")
    public void compensateDue() {
        BookingProperties.Compensation settings = properties.compensation();
        var claimed = transaction.execute(status -> orders.claimDueCompensations(Instant.now(), settings.lease(), 10));
        for (UUID orderId : claimed) {
            PaidOrder order = transaction.execute(status -> orders.lock(orderId).orElseThrow());
            Money captured = new Money(
                    order.gatewayAmountMinor() != null ? order.gatewayAmountMinor() : order.totalMinor(),
                    order.gatewayCurrency() != null ? order.gatewayCurrency() : order.currency());
            RefundOutcome outcome = refunds.refund(order.paymentId(), order.compensationOperationId(), orderId,
                    captured);
            transaction.executeWithoutResult(status -> {
                switch (outcome.outcome()) {
                    case SUCCEEDED -> orders.finishCompensation(orderId, true, outcome.reference(), null);
                    case FAILED -> {
                        log.error("Refund {} for order {} failed: {}", order.compensationOperationId(), orderId,
                                outcome.failureCode());
                        orders.finishCompensation(orderId, false, outcome.reference(), outcome.failureCode());
                    }
                    case PENDING -> orders.compensationRetryAt(orderId,
                            Instant.now().plus(backoff(settings, order.compensationAttempts())),
                            outcome.failureCode());
                }
            });
        }
    }

    private static Duration backoff(BookingProperties.Compensation settings, int attempts) {
        Duration wait = settings.backoff().multipliedBy(1L << Math.min(Math.max(attempts - 1, 0), 16));
        return wait.compareTo(settings.maxBackoff()) > 0 ? settings.maxBackoff() : wait;
    }
}
