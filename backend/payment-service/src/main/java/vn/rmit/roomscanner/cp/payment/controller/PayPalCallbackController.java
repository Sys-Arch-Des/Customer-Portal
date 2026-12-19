package vn.rmit.roomscanner.cp.payment.controller;

import java.net.URI;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

import vn.rmit.roomscanner.cp.payment.config.PaymentProperties;
import vn.rmit.roomscanner.cp.payment.psp.PayPalAdapter;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository.PaymentRecord;
import vn.rmit.roomscanner.cp.payment.service.SettlementService;
import vn.rmit.roomscanner.cp.payment.service.WebhookService;

/**
 * PayPal callbacks (public Gateway routes, no customer token). The return and cancel links only tell CP where to
 * look: CP asks PayPal for the real state and redirects the browser to the SPA, which reads HTTP-29. The webhook
 * is accepted only with a signature PayPal confirms.
 */
@RestController
@RequestMapping("/api/v1/payment-callbacks/paypal")
public class PayPalCallbackController {

    private static final Logger log = LoggerFactory.getLogger(PayPalCallbackController.class);
    private final SettlementService settlement;
    private final WebhookService webhooks;
    private final PaymentProperties properties;

    public PayPalCallbackController(SettlementService settlement, WebhookService webhooks,
                                    PaymentProperties properties) {
        this.settlement = settlement;
        this.webhooks = webhooks;
        this.properties = properties;
    }

    /** PayPal sends the buyer here after approval with {@code token} = PayPal order ID. CP captures server-side. */
    @GetMapping("/return")
    public ResponseEntity<Void> approved(@RequestParam(name = "token", required = false) String token) {
        UUID paymentId = null;
        try {
            if (token != null && !token.isBlank()) {
                paymentId = settlement.onApproval(PayPalAdapter.PROVIDER, token)
                        .map(outcome -> outcome.payment().paymentId()).orElse(null);
            }
        } catch (RuntimeException failure) {
            // The page reads the verified status; a failure here must not show a server error to the buyer.
            log.warn("PayPal return for order {} could not be settled now: {}", token, failure.getMessage());
            paymentId = lookup(token);
        }
        return redirect(paymentId);
    }

    /** PayPal sends the buyer here after "Cancel and return". Nothing was charged. */
    @GetMapping("/cancel")
    public ResponseEntity<Void> cancelled(@RequestParam(name = "token", required = false) String token) {
        UUID paymentId = null;
        try {
            if (token != null && !token.isBlank()) {
                paymentId = settlement.onCancel(PayPalAdapter.PROVIDER, token).map(PaymentRecord::paymentId)
                        .orElse(null);
            }
        } catch (RuntimeException failure) {
            log.warn("PayPal cancel for order {} could not be recorded now: {}", token, failure.getMessage());
        }
        return redirect(paymentId);
    }

    @PostMapping("/webhook")
    public ResponseEntity<Void> webhook(@RequestHeader HttpHeaders headers,
                                        @RequestBody(required = false) String body) {
        Map<String, String> lowerCase = new HashMap<>();
        headers.forEach((name, values) -> {
            if (!values.isEmpty()) {
                lowerCase.put(name.toLowerCase(Locale.ROOT), values.get(0));
            }
        });
        webhooks.onPayPal(lowerCase, body);
        return ResponseEntity.ok().build();
    }

    private UUID lookup(String token) {
        try {
            return settlement.find(PayPalAdapter.PROVIDER, token).map(PaymentRecord::paymentId).orElse(null);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /** {@code 303} to {@code /payments/{paymentId}} on the SPA, or {@code /payments/unknown}. */
    private ResponseEntity<Void> redirect(UUID paymentId) {
        URI target = UriComponentsBuilder.fromUri(properties.frontendBaseUrl())
                .path("/payments/{id}").buildAndExpand(paymentId == null ? "unknown" : paymentId.toString()).toUri();
        return ResponseEntity.status(HttpStatus.SEE_OTHER).location(target).build();
    }
}
