package vn.rmit.roomscanner.cp.membership.messaging;

import static vn.rmit.roomscanner.cp.messaging.InternalOperations.PAYMENT_CHECKOUT;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.membership.domain.MembershipException;
import vn.rmit.roomscanner.cp.membership.service.PaymentCheckouts;
import vn.rmit.roomscanner.cp.messaging.requestreply.RequestOutcome;
import vn.rmit.roomscanner.cp.messaging.requestreply.RequestReplyClient;

//Asks Payment for a checkout over Kafka request/reply (BE-U02). No answer is an unknown outcome, never a refusal.
@Component
public class KafkaPaymentCheckouts implements PaymentCheckouts {
    private static final Logger log = LoggerFactory.getLogger(KafkaPaymentCheckouts.class);

    private final RequestReplyClient client;
    private final Duration timeout;

    public KafkaPaymentCheckouts(RequestReplyClient client,
                                 @Value("${cp.membership.checkout-timeout:12s}") Duration timeout) {
        this.client = client;
        this.timeout = timeout;
    }

    @Override
    public Checkout open(CheckoutRequest request) {
        return switch (ask(request)) {
            case RequestOutcome.Success<Checkout> success -> usable(success.data(), request);
            case RequestOutcome.ErrorReply<Checkout> reply -> {
                if (reply.error().retryable()) {
                    throw unavailable(request, reply.error().code());
                }
                throw new CheckoutRefused(reply.error().code(), reply.error().message());
            }
            case RequestOutcome.Unknown<Checkout> unknown -> throw unavailable(request, "no reply");
        };
    }

    private RequestOutcome<Checkout> ask(CheckoutRequest request) {
        try {
            return client.request(PAYMENT_CHECKOUT, request.purposeRefId().toString(), request, Checkout.class)
                    .get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException slow) {
            throw unavailable(request, "no reply within " + timeout);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable(request, "interrupted");
        } catch (ExecutionException | IllegalStateException failed) {
            throw unavailable(request, failed.toString());
        }
    }

    private static Checkout usable(Checkout checkout, CheckoutRequest request) {
        if (checkout == null || checkout.cpPaymentId() == null || checkout.paymentStatus() == null
                || checkout.checkoutUrl() == null || !checkout.checkoutUrl().startsWith("https://")) {
            throw unavailable(request, "unusable checkout");
        }
        return checkout;
    }

    private static MembershipException unavailable(CheckoutRequest request, String reason) {
        log.warn("No checkout for membership purchase {}: {}", request.purposeRefId(), reason);
        return new MembershipException(HttpStatus.SERVICE_UNAVAILABLE, "PAYMENT_TEMPORARILY_UNAVAILABLE",
                "Payments are temporarily unavailable. Try again in a moment.");
    }
}
