package vn.rmit.roomscanner.cp.membership.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import vn.rmit.roomscanner.cp.membership.domain.MembershipException;
import vn.rmit.roomscanner.cp.membership.domain.MembershipPlan;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.Money;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.PurchaseView;
import vn.rmit.roomscanner.cp.membership.repository.MembershipRepository;
import vn.rmit.roomscanner.cp.membership.repository.MembershipRepository.Attempt;
import vn.rmit.roomscanner.cp.membership.service.PaymentCheckouts.Checkout;
import vn.rmit.roomscanner.cp.membership.service.PaymentCheckouts.CheckoutRefused;
import vn.rmit.roomscanner.cp.membership.service.PaymentCheckouts.CheckoutRequest;

/* HTTP-10. A customer has one open purchase. Asking again returns its open PayPal checkout; after a failed, cancelled
 * or expired attempt the same purchase gets a new one. Nothing here grants Premium: only Payment's verified event does.
 */
@Service
public class PurchaseService {
    private static final Logger log = LoggerFactory.getLogger(PurchaseService.class);
    // This attempt is over and took no money, so the purchase may start another one.
    private static final Set<String> CLOSED = Set.of("PAYMENT_ATTEMPT_CLOSED", "CHECKOUT_EXPIRED",
            "PAYMENT_PROVIDER_REJECTED");
    private static final Set<String> CONFLICTS = Set.of("PAYMENT_ATTEMPT_CLOSED", "CHECKOUT_EXPIRED",
            "PAYMENT_ATTEMPT_IN_PROGRESS");
    private static final Set<String> UNPROCESSABLE = Set.of("PAYMENT_PROVIDER_REJECTED",
            "PAYMENT_PROVIDER_NOT_SUPPORTED", "CURRENCY_NOT_SUPPORTED", "AMOUNT_BELOW_MINIMUM");

    private final MembershipRepository memberships;
    private final PaymentCheckouts payments;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final Duration checkoutWindow;

    public PurchaseService(MembershipRepository memberships, PaymentCheckouts payments,
                           TransactionTemplate transaction, Clock clock,
                           @Value("${cp.membership.checkout-window:30m}") Duration checkoutWindow) {
        this.memberships = memberships;
        this.payments = payments;
        this.transaction = transaction;
        this.clock = clock;
        this.checkoutWindow = checkoutWindow;
    }

    public PurchaseView start(UUID customerId, String paymentProvider) {
        if (paymentProvider == null || paymentProvider.isBlank()) {
            throw new MembershipException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Choose a payment provider.");
        }
        String provider = paymentProvider.trim().toUpperCase(Locale.ROOT);
        // Payment is asked outside the transactions, so no row stays locked while PayPal answers.
        Attempt attempt = transaction.execute(status -> currentAttempt(customerId));
        try {
            return open(attempt, provider);
        } catch (CheckoutRefused refused) {
            if (!CLOSED.contains(refused.code())) {
                throw refusal(refused);
            }
        }
        int closedNo = attempt.attemptNo();
        Attempt next = transaction.execute(status -> attemptAfter(customerId, closedNo));
        try {
            return open(next, provider);
        } catch (CheckoutRefused refused) {
            throw refusal(refused);
        }
    }

    // The open purchase with an attempt that can still be paid. Creates either one if it is missing.
    private Attempt currentAttempt(UUID customerId) {
        if (memberships.findEffective(customerId, clock.instant()).isPresent()) {
            throw alreadyActive();
        }
        MembershipPlan plan = memberships.findPlanOnSale(MembershipPlan.PREMIUM_ANNUAL)
                .orElseThrow(() -> new MembershipException(HttpStatus.UNPROCESSABLE_ENTITY, "PREMIUM_NOT_ON_SALE",
                        "Premium is not on sale right now."));
        memberships.insertPending(UUID.randomUUID(), customerId, plan);
        Attempt attempt = lockPurchase(customerId);
        boolean payable = attempt.attemptNo() > 0 && attempt.payBy().isAfter(clock.instant());
        return payable ? attempt : memberships.nextAttempt(attempt, payBy());
    }

    // The attempt after {@code closedNo}. A parallel request may have started it already.
    private Attempt attemptAfter(UUID customerId, int closedNo) {
        Attempt attempt = lockPurchase(customerId);
        return attempt.attemptNo() > closedNo ? attempt : memberships.nextAttempt(attempt, payBy());
    }

    // A payment can activate the previous purchase after the first check, and the insert then opens a second one.
    // With the open purchase locked, Premium is checked again; the exception rolls the new purchase back.
    private Attempt lockPurchase(UUID customerId) {
        Attempt attempt = memberships.lockAttempt(customerId).orElseThrow(PurchaseService::alreadyActive);
        if (memberships.lockActive(customerId).filter(paid -> paid.periodEnd().isAfter(clock.instant())).isPresent()) {
            throw alreadyActive();
        }
        return attempt;
    }

    // Whole seconds: the database rounds nanoseconds, and a repeated request must send the same value.
    private Instant payBy() {
        return clock.instant().plus(checkoutWindow).truncatedTo(ChronoUnit.SECONDS);
    }

    private PurchaseView open(Attempt attempt, String provider) {
        Money price = new Money(attempt.amountMinor(), attempt.currency());
        Checkout checkout = payments.open(new CheckoutRequest("MEMBERSHIP", attempt.subscriptionId(),
                attempt.customerId(), "membership-" + attempt.subscriptionId() + "-" + attempt.attemptNo(), provider,
                price, attempt.payBy()));
        return new PurchaseView(attempt.subscriptionId(), checkout.cpPaymentId(), "STANDARD",
                checkout.paymentProvider(), checkout.paymentStatus(), price, price, null, checkout.checkoutUrl(),
                checkout.expiresAt());
    }

    private static MembershipException refusal(CheckoutRefused refused) {
        if ("PAYMENT_ALREADY_SUCCEEDED".equals(refused.code())) {
            return new MembershipException(HttpStatus.CONFLICT, refused.code(),
                    "Your payment was received. Premium will be active in a moment.");
        }
        if (CONFLICTS.contains(refused.code())) {
            return new MembershipException(HttpStatus.CONFLICT, refused.code(), refused.getMessage());
        }
        if (UNPROCESSABLE.contains(refused.code())) {
            return new MembershipException(HttpStatus.UNPROCESSABLE_ENTITY, refused.code(), refused.getMessage());
        }
        // A code the customer cannot act on, such as a malformed request from this service.
        log.error("Payment refused a membership checkout: {} {}", refused.code(), refused.getMessage());
        return new MembershipException(HttpStatus.SERVICE_UNAVAILABLE, "PAYMENT_TEMPORARILY_UNAVAILABLE",
                "Payments are temporarily unavailable. Try again in a moment.");
    }

    private static MembershipException alreadyActive() {
        return new MembershipException(HttpStatus.CONFLICT, "PREMIUM_ALREADY_ACTIVE", "You already have Premium.");
    }
}
