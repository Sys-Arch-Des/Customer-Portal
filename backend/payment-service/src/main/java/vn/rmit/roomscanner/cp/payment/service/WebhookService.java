package vn.rmit.roomscanner.cp.payment.service;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.payment.domain.PaymentException;
import vn.rmit.roomscanner.cp.payment.domain.PaymentStatus;
import vn.rmit.roomscanner.cp.payment.psp.AdapterRegistry;
import vn.rmit.roomscanner.cp.payment.psp.PayPalAdapter;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.PspUnavailable;
import vn.rmit.roomscanner.cp.payment.repository.GatewayEventRepository;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository.PaymentRecord;

/**
 * {@code POST /api/v1/payment-callbacks/paypal/webhook}. A delivery is used only after PayPal confirms its
 * signature, and even then its body is only a hint: CP asks PayPal for the capture before it changes a status.
 * Each event ID is processed once. A delivery whose outcome PayPal could not confirm answers {@code 503}, so
 * PayPal sends it again.
 */
@Service
public class WebhookService {

    private static final Logger log = LoggerFactory.getLogger(WebhookService.class);
    private static final Set<String> CAPTURE_EVENTS = Set.of("PAYMENT.CAPTURE.COMPLETED", "PAYMENT.CAPTURE.PENDING",
            "PAYMENT.CAPTURE.DENIED", "PAYMENT.CAPTURE.DECLINED");
    private static final Set<String> TERMINAL_CAPTURE_EVENTS = Set.of("PAYMENT.CAPTURE.COMPLETED",
            "PAYMENT.CAPTURE.DENIED", "PAYMENT.CAPTURE.DECLINED");
    private static final String ORDER_APPROVED = "CHECKOUT.ORDER.APPROVED";

    private final AdapterRegistry registry;
    private final PaymentRepository payments;
    private final GatewayEventRepository events;
    private final SettlementService settlement;
    private final TransactionTemplate transaction;
    private final ObjectMapper json;

    public WebhookService(AdapterRegistry registry, PaymentRepository payments, GatewayEventRepository events,
                          SettlementService settlement, TransactionTemplate transaction, ObjectMapper json) {
        this.registry = registry;
        this.payments = payments;
        this.events = events;
        this.settlement = settlement;
        this.transaction = transaction;
        this.json = json;
    }

    public void onPayPal(Map<String, String> headers, String rawBody) {
        JsonNode event;
        try {
            event = json.readTree(rawBody == null ? "" : rawBody);
        } catch (Exception unreadable) {
            event = null;
        }
        if (event == null || !event.isObject() || event.path("id").asText("").isBlank()
                || event.path("event_type").asText("").isBlank()) {
            throw PaymentException.invalid("body", "Expected a PayPal webhook event.");
        }
        boolean verified;
        try {
            verified = registry.adapter(PayPalAdapter.PROVIDER).verifyWebhook(headers, rawBody);
        } catch (PspUnavailable unavailable) {
            log.warn("Could not verify PayPal webhook {}: {}", event.path("id").asText(), unavailable.getMessage());
            throw PaymentException.unavailable("WEBHOOK_VERIFICATION_UNAVAILABLE",
                    "The webhook could not be verified now.");
        }
        if (!verified) {
            log.warn("Rejected PayPal webhook {} with an invalid signature", event.path("id").asText());
            throw new PaymentException(HttpStatus.BAD_REQUEST, "WEBHOOK_SIGNATURE_INVALID",
                    "The webhook signature is not valid.");
        }

        String eventId = event.path("id").asText();
        String type = event.path("event_type").asText();
        JsonNode resource = event.path("resource");
        String orderReference = ORDER_APPROVED.equals(type) ? resource.path("id").asText(null)
                : CAPTURE_EVENTS.contains(type)
                        ? resource.path("supplementary_data").path("related_ids").path("order_id").asText(null)
                        : null;
        boolean pending = Boolean.TRUE.equals(transaction.execute(status -> events.recordAndCheckPending(
                PayPalAdapter.PROVIDER, eventId, type, resource.path("id").asText(null))));
        if (!pending) {
            return;
        }
        Optional<PaymentRecord> payment = orderReference == null ? Optional.empty()
                : payments.findByOrderReference(PayPalAdapter.PROVIDER, orderReference);
        UUID paymentId = payment.map(PaymentRecord::paymentId).orElse(null);
        if (paymentId != null) {
            PaymentStatus before = payment.get().status();
            if ("PAYMENT.CAPTURE.COMPLETED".equals(type)
                    && (before == PaymentStatus.FAILED || before == PaymentStatus.EXPIRED)) {
                // CP closes an attempt only when no capture POST was sent or PayPal answered it definitively, so
                // this should never happen. Kept visible for a manual check instead of rewriting a final state.
                log.error("PayPal reports capture {} completed for payment {}, which CP closed as {}",
                        resource.path("id").asText(null), paymentId, before);
            }
            SettlementService.Outcome outcome = settlement.settle(paymentId);
            // A final capture event whose capture PayPal still shows as pending stays unprocessed: the 503 makes
            // PayPal deliver it again once the capture query agrees.
            boolean stillOpen = TERMINAL_CAPTURE_EVENTS.contains(type) && outcome.payment().status().open();
            if (!outcome.resolved() || stillOpen) {
                throw PaymentException.unavailable("PAYMENT_PROVIDER_UNAVAILABLE",
                        "PayPal did not confirm the payment yet.");
            }
        }
        transaction.executeWithoutResult(status -> events.markProcessed(PayPalAdapter.PROVIDER, eventId, paymentId));
        log.info("PayPal webhook {} {} processed for payment {}", eventId, type, paymentId);
    }
}
