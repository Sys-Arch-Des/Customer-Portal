package vn.rmit.roomscanner.cp.payment.psp;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import vn.rmit.roomscanner.cp.payment.config.PaymentProperties;
import vn.rmit.roomscanner.cp.payment.domain.FailureCause;
import vn.rmit.roomscanner.cp.payment.domain.PaymentPurpose;

/**
 * PayPal REST adapter: Orders v2 pay-now ({@code intent=CAPTURE}), escrow ({@code intent=AUTHORIZE}, then Payments v2
 * capture or void of the authorization, M2-41), Payments v2 capture lookup and webhook verification. Every write sends a {@code PayPal-Request-Id} derived from CP's payment ID, so a retry after a
 * timeout returns PayPal's first answer instead of creating or capturing again.
 */
@Component
public class PayPalAdapter implements PspAdapter, PspAdapter.MerchantPayouts {

    public static final String PROVIDER = "PAYPAL";
    private static final Logger log = LoggerFactory.getLogger(PayPalAdapter.class);
    /** Refund issues that mean an earlier call with the same request ID is still running. */
    private static final Set<String> IN_PROGRESS = Set.of("PREVIOUS_REQUEST_IN_PROGRESS", "RESOURCE_CONFLICT");
    private static final List<String> WEBHOOK_HEADERS = List.of("paypal-auth-algo", "paypal-cert-url",
            "paypal-transmission-id", "paypal-transmission-sig", "paypal-transmission-time");

    private final RestClient paypal;
    private final ObjectMapper json;
    private final PaymentProperties.PayPal settings;
    private final Clock clock;
    private String accessToken;
    private Instant tokenExpiresAt = Instant.EPOCH;

    public PayPalAdapter(@Qualifier("paypalRestClient") RestClient paypalRestClient, ObjectMapper json, PaymentProperties properties, Clock clock) {
        this.paypal = paypalRestClient;
        this.json = json;
        this.settings = properties.paypal();
        this.clock = clock;
    }

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public boolean configured() {
        return settings.hasCredentials();
    }

    @Override
    public CheckoutSession createCheckout(CheckoutCommand command) {
        ObjectNode body = json.createObjectNode().put("intent", command.authorize() ? "AUTHORIZE" : "CAPTURE");
        ObjectNode unit = body.putArray("purchase_units").addObject()
                .put("reference_id", command.paymentId().toString())
                .put("custom_id", command.purposeRefId().toString())
                .put("invoice_id", command.paymentId().toString())
                .put("description", command.purpose() == PaymentPurpose.BOOKING
                        ? "RoomScanner booking" : "RoomScanner Premium membership");
        unit.putObject("amount").put("currency_code", command.currency())
                .put("value", decimal(command.amountMinor(), command.currency()));
        body.putObject("payment_source").putObject("paypal").putObject("experience_context")
                .put("brand_name", settings.brandName())
                .put("user_action", "PAY_NOW")
                .put("shipping_preference", "NO_SHIPPING")
                .put("return_url", command.returnUrl().toString())
                .put("cancel_url", command.cancelUrl().toString());

        JsonNode order = send("create order", () -> paypal.post().uri("/v2/checkout/orders")
                .headers(h -> write(h, "cp-" + command.paymentId() + "-create"))
                .body(body.toString()).retrieve().body(String.class));
        String orderId = order.path("id").asText("");
        URI approve = approveLink(order);
        if (orderId.isBlank() || approve == null) {
            throw new PspUnavailable("PayPal order reply has no ID or approval link", null);
        }
        return new CheckoutSession(orderId, approve);
    }

    @Override
    public CaptureResult capture(String orderReference, String requestId, Instant sendBefore) {
        // The token may need an OAuth round trip first; the deadline is checked after it, right before the POST.
        String bearer = token();
        if (!clock.instant().isBefore(sendBefore)) {
            throw new CaptureDeadlinePassed();
        }
        try {
            JsonNode order = send("capture order", () -> paypal.post()
                    .uri("/v2/checkout/orders/{id}/capture", orderReference)
                    .headers(h -> {
                        h.setBearerAuth(bearer);
                        h.setContentType(MediaType.APPLICATION_JSON);
                        h.set("PayPal-Request-Id", requestId);
                        h.set("Prefer", "return=representation");
                    })
                    .body("{}").retrieve().body(String.class));
            return fromOrder(order);
        } catch (PspRejected rejected) {
            String issue = rejected.failure().code();
            return switch (issue) {
                // Not approved yet, or PayPal needs the buyer again (for example 3-D Secure): nothing was charged.
                case "ORDER_NOT_APPROVED", "PAYER_ACTION_REQUIRED" -> CaptureResult.notApproved();
                case "ORDER_ALREADY_CAPTURED" -> capturedBefore(orderReference);
                default -> CaptureResult.failed(null, rejected.failure());
            };
        }
    }

    // ------------------------------------------------------------------ escrow (M2-41)

    /** Authorization issues that mean the order was authorized before (a retry): read the order instead. */
    private static final Set<String> ALREADY_AUTHORIZED = Set.of("ORDER_ALREADY_AUTHORIZED");
    /** Issues of a capture or void that mean the authorization was captured already. */
    private static final Set<String> ALREADY_CAPTURED = Set.of("AUTHORIZATION_ALREADY_CAPTURED",
            "PREVIOUSLY_CAPTURED");
    /** Issues of a void that mean no money can move any more. */
    private static final Set<String> ALREADY_CLOSED = Set.of("PREVIOUSLY_VOIDED", "AUTHORIZATION_VOIDED",
            "AUTHORIZATION_EXPIRED");

    /**
     * {@code POST /v2/checkout/orders/{id}/authorize}. The reply is the order with
     * {@code purchase_units[0].payments.authorizations[0]}.
     */
    @Override
    public AuthorizationResult authorize(String orderReference, String requestId, Instant sendBefore) {
        String bearer = token();
        if (!clock.instant().isBefore(sendBefore)) {
            throw new CaptureDeadlinePassed();
        }
        try {
            JsonNode order = send("authorize order", () -> paypal.post()
                    .uri("/v2/checkout/orders/{id}/authorize", orderReference)
                    .headers(h -> {
                        h.setBearerAuth(bearer);
                        h.setContentType(MediaType.APPLICATION_JSON);
                        h.set("PayPal-Request-Id", requestId);
                        h.set("Prefer", "return=representation");
                    })
                    .body("{}").retrieve().body(String.class));
            return fromOrderAuthorization(order);
        } catch (PspRejected rejected) {
            String issue = rejected.failure().code();
            if ("ORDER_NOT_APPROVED".equals(issue) || "PAYER_ACTION_REQUIRED".equals(issue)) {
                return AuthorizationResult.of(AuthorizationResult.Kind.NOT_APPROVED, null);
            }
            if (ALREADY_AUTHORIZED.contains(issue)) {
                return findAuthorization(orderReference);
            }
            return new AuthorizationResult(AuthorizationResult.Kind.FAILED, null, rejected.failure(), null);
        }
    }

    /**
     * {@code POST /v2/payments/authorizations/{id}/capture} with the full amount and {@code final_capture: true}. The
     * reply is a capture and maps like a pay-now capture.
     */
    @Override
    public CaptureResult captureAuthorization(String orderReference, String authorizationReference,
                                              String requestId, long amountMinor, String currency,
                                              Instant sendBefore) {
        String bearer = token();
        if (!clock.instant().isBefore(sendBefore)) {
            throw new CaptureDeadlinePassed();
        }
        ObjectNode body = json.createObjectNode().put("final_capture", true);
        body.putObject("amount").put("currency_code", currency).put("value", decimal(amountMinor, currency));
        try {
            JsonNode capture = send("capture authorization", () -> paypal.post()
                    .uri("/v2/payments/authorizations/{id}/capture", authorizationReference)
                    .headers(h -> {
                        h.setBearerAuth(bearer);
                        h.setContentType(MediaType.APPLICATION_JSON);
                        h.set("PayPal-Request-Id", requestId);
                        h.set("Prefer", "return=representation");
                    })
                    .body(body.toString()).retrieve().body(String.class));
            return fromCapture(capture);
        } catch (PspRejected rejected) {
            String issue = rejected.failure().code();
            if (ALREADY_CAPTURED.contains(issue)) {
                return capturedBefore(orderReference);
            }
            // Declined, or the authorization was voided or expired: nothing was captured.
            return CaptureResult.failed(null, rejected.failure());
        }
    }

    /** {@code POST /v2/payments/authorizations/{id}/void}; PayPal answers {@code 204} or the voided authorization. */
    @Override
    public VoidResult voidAuthorization(String authorizationReference, String requestId) {
        try {
            // 409: PayPal is still running an earlier call with this request ID.
            send("void authorization", true, () -> paypal.post()
                    .uri("/v2/payments/authorizations/{id}/void", authorizationReference)
                    .headers(h -> write(h, requestId))
                    .retrieve().body(String.class));
            return new VoidResult(VoidResult.Kind.VOIDED);
        } catch (PspRejected rejected) {
            String issue = rejected.failure().code();
            if (ALREADY_CAPTURED.contains(issue)) {
                return new VoidResult(VoidResult.Kind.CAPTURED);
            }
            if (ALREADY_CLOSED.contains(issue)) {
                return new VoidResult(VoidResult.Kind.VOIDED);
            }
            // Another refusal does not say what happened to the money: ask PayPal for the authorization.
            AuthorizationResult current = queryAuthorization(authorizationReference);
            return switch (current.kind()) {
                case CLOSED, FAILED -> new VoidResult(VoidResult.Kind.VOIDED);
                case CAPTURED -> new VoidResult(VoidResult.Kind.CAPTURED);
                default -> throw new PspUnavailable("PayPal refused the void (" + issue + ") of authorization "
                        + "that is still " + current.kind(), rejected);
            };
        }
    }

    @Override
    public AuthorizationResult queryAuthorization(String authorizationReference) {
        try {
            return fromAuthorization(get("/v2/payments/authorizations/{id}", authorizationReference), null);
        } catch (PspRejected rejected) {
            // CP created this authorization, so a refusal to show it is not an answer about money.
            throw new PspUnavailable("PayPal refused to show authorization: " + rejected.failure().code(), rejected);
        }
    }

    @Override
    public AuthorizationResult findAuthorization(String orderReference) {
        try {
            return fromOrderAuthorization(get("/v2/checkout/orders/{id}", orderReference));
        } catch (PspRejected rejected) {
            throw new PspUnavailable("PayPal refused to show order: " + rejected.failure().code(), rejected);
        }
    }

    private AuthorizationResult fromOrderAuthorization(JsonNode order) {
        String payer = order.path("payer").path("payer_id").asText("");
        JsonNode authorizations = order.path("purchase_units").path(0).path("payments").path("authorizations");
        if (authorizations.isArray() && !authorizations.isEmpty()) {
            return fromAuthorization(authorizations.get(0), payer.isBlank() ? null : payer);
        }
        String status = order.path("status").asText("");
        if (status.equals("APPROVED") || status.equals("PAYER_ACTION_REQUIRED") || status.equals("CREATED")) {
            return new AuthorizationResult(AuthorizationResult.Kind.NOT_APPROVED, null, null,
                    payer.isBlank() ? null : payer);
        }
        throw new PspUnavailable("PayPal order " + order.path("id").asText("") + " is " + status
                + " without an authorization", null);
    }

    /** Authorization status of Payments v2: {@code CREATED} is the only state CP captures from. */
    private static AuthorizationResult fromAuthorization(JsonNode authorization, String payer) {
        String id = authorization.path("id").asText(null);
        String reason = authorization.path("status_details").path("reason").asText(null);
        AuthorizationResult.Kind kind = switch (authorization.path("status").asText("")) {
            case "CREATED" -> AuthorizationResult.Kind.AUTHORIZED;
            case "PENDING" -> AuthorizationResult.Kind.PENDING;
            case "CAPTURED", "PARTIALLY_CAPTURED" -> AuthorizationResult.Kind.CAPTURED;
            case "VOIDED", "EXPIRED" -> AuthorizationResult.Kind.CLOSED;
            case "DENIED" -> AuthorizationResult.Kind.FAILED;
            default -> throw new PspUnavailable("PayPal authorization " + id + " has an unknown status", null);
        };
        FailureCause cause = kind != AuthorizationResult.Kind.FAILED ? null
                : reason == null ? FailureCause.AUTHORIZATION_DENIED : FailureCause.paypal(reason);
        return new AuthorizationResult(kind, id, cause, payer);
    }

    private CaptureResult capturedBefore(String orderReference) {
        try {
            return fromOrder(get("/v2/checkout/orders/{id}", orderReference));
        } catch (PspRejected unreadable) {
            return CaptureResult.unresolved(null);
        }
    }

    @Override
    public CaptureResult queryOrder(String orderReference) {
        try {
            return fromOrder(get("/v2/checkout/orders/{id}", orderReference));
        } catch (PspRejected rejected) {
            // CP created this order, so a refusal to show it is not an answer about money.
            throw new PspUnavailable("PayPal refused to show order: " + rejected.failure().code(), rejected);
        }
    }

    @Override
    public CaptureResult queryCapture(String captureReference) {
        try {
            return fromCapture(get("/v2/payments/captures/{id}", captureReference));
        } catch (PspRejected rejected) {
            // The capture exists on our side, so a refusal to show it is not a payment outcome.
            throw new PspUnavailable("PayPal refused to show capture: " + rejected.failure().code(), rejected);
        }
    }

    @Override
    public CaptureResult queryCaptureOfOrder(String orderReference, String captureReference) {
        JsonNode capture;
        try {
            capture = get("/v2/payments/captures/{id}", captureReference);
        } catch (PspRejected rejected) {
            throw new PspUnavailable("PayPal refused to show capture: " + rejected.failure().code(), rejected);
        }
        // Payments v2 names the Orders v2 order a capture was taken for; anything else is not this attempt's charge.
        String related = capture.path("supplementary_data").path("related_ids").path("order_id").asText("");
        if (!related.equals(orderReference)) {
            throw new PspUnavailable("PayPal shows capture " + captureReference + " under order '" + related
                    + "', not " + orderReference, null);
        }
        return fromCapture(capture);
    }

    @Override
    public RefundResult refund(String captureReference, String requestId, long amountMinor, String currency) {
        ObjectNode body = json.createObjectNode();
        body.putObject("amount").put("currency_code", currency).put("value", decimal(amountMinor, currency));
        JsonNode refund;
        try {
            // 409: PayPal is still running an earlier call with this request ID, so the refund is not decided yet.
            refund = send("refund capture", true, () -> paypal.post()
                    .uri("/v2/payments/captures/{id}/refund", captureReference)
                    .headers(h -> {
                        write(h, requestId);
                        h.set("Prefer", "return=representation");
                    })
                    .body(body.toString()).retrieve().body(String.class));
        } catch (PspRejected rejected) {
            String issue = rejected.failure().code();
            // Refunded already (for example by hand in the PayPal dashboard): the money is back with the customer.
            if ("CAPTURE_FULLY_REFUNDED".equals(issue)) {
                return new RefundResult(RefundResult.Kind.COMPLETED, null, null);
            }
            // PayPal asks to retry with the same PayPal-Request-Id: the first call may still return the money.
            if (IN_PROGRESS.contains(issue)) {
                return new RefundResult(RefundResult.Kind.PENDING, null, null);
            }
            return new RefundResult(RefundResult.Kind.FAILED, null, issue);
        }
        String id = refund.path("id").asText(null);
        return switch (refund.path("status").asText("")) {
            case "COMPLETED" -> new RefundResult(RefundResult.Kind.COMPLETED, id, null);
            case "FAILED", "CANCELLED" -> new RefundResult(RefundResult.Kind.FAILED, id,
                    refund.path("status_details").path("reason").asText("REFUND_" + refund.path("status").asText()));
            // PENDING, or a value PayPal adds later: not final, the same request ID is asked again.
            default -> new RefundResult(RefundResult.Kind.PENDING, id, null);
        };
    }

    @Override
    public String payerOf(String orderReference) {
        try {
            String payer = get("/v2/checkout/orders/{id}", orderReference).path("payer").path("payer_id").asText("");
            return payer.isBlank() ? null : payer;
        } catch (PspRejected rejected) {
            throw new PspUnavailable("PayPal refused to show order: " + rejected.failure().code(), rejected);
        }
    }

    /**
     * Payouts v1 {@code POST /v1/payments/payouts}, authenticated as the provider's own app. One item to a payer ID.
     * PayPal answers {@code 201} with the batch header; the item status is read with {@link #queryPayout}. A reused
     * {@code sender_batch_id} is refused with a link to the first batch, which is then read instead.
     */
    @Override
    public void prepareSource(SourceCredentials source) {
        sourceToken(source);
    }

    @Override
    public PayoutResult payout(SourceCredentials source, String requestId, String receiverPayerId, long amountMinor,
                               String currency, String note) {
        return submit(source, requestId, payoutBody(requestId, requestId, "PAYPAL_ID",
                receiverPayerId, amountMinor, currency, note, "RoomScanner: your booking payment is returned"));
    }

    @Override
    public String releaseBody(String operation, String type, String receiver, long amount, String currency) {
        return payoutBody("rs-release-" + operation, operation, type, receiver, amount, currency,
                "RoomScanner booking release", "RoomScanner: booking payment");
    }

    @Override
    public PayoutResult release(String operation, String body, String batch, boolean cancelling) {
        PayoutResult result = batch == null ? submit(null, "rs-release-" + operation, body) : queryPayout(null, batch);
        if (cancelling && "UNCLAIMED".equals(result.failureCode()) && result.itemReference() != null) {
            // A concurrent claim may win. Only the subsequent batch query decides the outcome.
            try {
                paypal.post().uri("/v1/payments/payouts-item/{id}/cancel", result.itemReference())
                        .headers(h -> h.setBearerAuth(token())).retrieve().toBodilessEntity();
            } catch (RestClientException uncertain) {
                log.warn("Checking unclaimed payout again after cancellation request for {}", operation);
            }
            return queryPayout(null, result.batchReference());
        }
        return result;
    }

    // PayPal allows 63 characters per item. Keep the full business ID in the ledger and batch.
    private static String payoutItemId(String id) {
        if (id.length() <= 63) return id;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.UTF_8));
            return "rs-" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private String payoutBody(String requestId, String itemId, String type, String receiverPayerId,
                              long amountMinor, String currency, String note, String subject) {
        ObjectNode body = json.createObjectNode();
        body.putObject("sender_batch_header").put("sender_batch_id", requestId)
                .put("recipient_type", type)
                .put("email_subject", subject)
                .put("email_message", note);
        ObjectNode item = body.putArray("items").addObject()
                .put("recipient_type", type)
                .put("receiver", receiverPayerId)
                .put("note", note)
                .put("sender_item_id", payoutItemId(itemId));
        item.putObject("amount").put("currency", currency).put("value", decimal(amountMinor, currency));
        return body.toString();
    }

    private PayoutResult submit(SourceCredentials source, String requestId, String payload) {
        String bearer = source == null ? token() : sourceToken(source);
        String reply;
        try {
            reply = paypal.post().uri("/v1/payments/payouts")
                    .headers(h -> {
                        h.setBearerAuth(bearer);
                        h.setContentType(MediaType.APPLICATION_JSON);
                        h.set("PayPal-Request-Id", requestId);
                    })
                    .body(payload).retrieve().body(String.class);
        } catch (RestClientResponseException response) {
            int status = response.getStatusCode().value();
            if (status == 401) {
                if (source == null) forgetToken(); else forgetSourceToken(source);
            }
            if (status == 403) {
                // NOT_AUTHORIZED: the provider's app has no Payouts permission, so PayPal created no batch.
                return new PayoutResult(PayoutResult.Kind.NOT_PERMITTED, null, null,
                        issue(response.getResponseBodyAsString()));
            }
            if (response.getStatusCode().is5xxServerError() || status == 401 || status == 429 || status == 409) {
                throw new PspUnavailable("PayPal create payout answered " + status, response);
            }
            JsonNode error = readOrEmpty(response.getResponseBodyAsString());
            String original = batchLink(error);
            if (original != null) {
                // Duplicate sender_batch_id: the first call created the batch; read it.
                return queryPayout(source, original);
            }
            String issue = issue(response.getResponseBodyAsString());
            return new PayoutResult(PayoutResult.Kind.FAILED, null, null, issue);
        } catch (ResourceAccessException unreachable) {
            throw new PspUnavailable("PayPal create payout got no answer", unreachable);
        } catch (RestClientException other) {
            throw new PspUnavailable("PayPal create payout failed", other);
        }
        JsonNode batch = readOrEmpty(reply);
        String batchId = batch.path("batch_header").path("payout_batch_id").asText("");
        if (batchId.isBlank()) {
            throw new PspUnavailable("PayPal payout reply has no payout_batch_id", null);
        }
        return fromBatch(batchId, batch);
    }

    @Override
    public PayoutResult queryPayout(SourceCredentials source, String batchReference) {
        String bearer = source == null ? token() : sourceToken(source);
        String reply;
        try {
            reply = paypal.get().uri("/v1/payments/payouts/{id}", batchReference)
                    .headers(h -> h.setBearerAuth(bearer)).retrieve().body(String.class);
        } catch (RestClientResponseException response) {
            if (response.getStatusCode().value() == 401) {
                if (source == null) forgetToken(); else forgetSourceToken(source);
            }
            // CP created this batch, so a refusal to show it is not an answer about money.
            throw new PspUnavailable("PayPal show payout answered " + response.getStatusCode().value(), response);
        } catch (RestClientException unreachable) {
            throw new PspUnavailable("PayPal show payout got no answer", unreachable);
        }
        return fromBatch(batchReference, readOrEmpty(reply));
    }

    /**
     * Item {@code transaction_status}: {@code SUCCESS} is the only success; {@code FAILED}, {@code DENIED},
     * {@code BLOCKED}, {@code RETURNED}, {@code REFUNDED} and {@code REVERSED} are final failures; {@code PENDING},
     * {@code UNCLAIMED}, {@code ONHOLD}, {@code NEW} or a new value are not final. Without items, a {@code DENIED}
     * or {@code CANCELED} batch is a failure and anything else is pending.
     */
    private PayoutResult fromBatch(String batchId, JsonNode batch) {
        JsonNode item = batch.path("items").path(0);
        if (item.isMissingNode()) {
            String batchStatus = batch.path("batch_header").path("batch_status").asText("");
            return switch (batchStatus) {
                case "DENIED", "CANCELED" -> new PayoutResult(PayoutResult.Kind.FAILED, batchId, null,
                        "PAYOUT_BATCH_" + batchStatus);
                default -> new PayoutResult(PayoutResult.Kind.PENDING, batchId, null, null);
            };
        }
        String itemId = item.path("payout_item_id").asText(null);
        String status = item.path("transaction_status").asText("");
        return switch (status) {
            case "SUCCESS" -> new PayoutResult(PayoutResult.Kind.SUCCEEDED, batchId, itemId, null);
            case "UNCLAIMED" -> new PayoutResult(PayoutResult.Kind.PENDING, batchId, itemId, "UNCLAIMED");
            case "FAILED", "DENIED", "BLOCKED", "RETURNED", "REFUNDED", "REVERSED" -> {
                String name = item.path("errors").path("name").asText("");
                yield new PayoutResult(PayoutResult.Kind.FAILED, batchId, itemId,
                        name.isBlank() ? "PAYOUT_" + status : truncate(name));
            }
            default -> new PayoutResult(PayoutResult.Kind.PENDING, batchId, itemId, null);
        };
    }

    /** The batch ID in a duplicate-{@code sender_batch_id} refusal's HATEOAS link, if any. */
    private static String batchLink(JsonNode error) {
        for (JsonNode link : error.path("links")) {
            String href = link.path("href").asText("");
            int at = href.indexOf("/v1/payments/payouts/");
            if (at >= 0) {
                String id = href.substring(at + "/v1/payments/payouts/".length()).split("[/?#]")[0];
                if (!id.isBlank()) {
                    return id;
                }
            }
        }
        for (JsonNode detail : error.path("details")) {
            JsonNode found = detail.path("links");
            if (!found.isMissingNode()) {
                String id = batchLink(detail);
                if (id != null) {
                    return id;
                }
            }
        }
        return null;
    }

    private static String truncate(String code) {
        return code.length() > 60 ? code.substring(0, 60) : code;
    }

    private JsonNode readOrEmpty(String body) {
        try {
            return json.readTree(body == null || body.isBlank() ? "{}" : body);
        } catch (JsonProcessingException unreadable) {
            return json.createObjectNode();
        }
    }

    @Override
    public boolean verifyWebhook(Map<String, String> headers, String rawBody) {
        if (settings.webhookId().isBlank()) {
            throw new PspUnavailable("PAYPAL_WEBHOOK_ID is not configured", null);
        }
        StringBuilder request = new StringBuilder("{");
        try {
            for (String header : WEBHOOK_HEADERS) {
                String value = headers.get(header);
                if (value == null || value.isBlank()) {
                    return false;
                }
                request.append(json.writeValueAsString(header.substring("paypal-".length()).replace('-', '_')))
                        .append(':').append(json.writeValueAsString(value)).append(',');
            }
            request.append("\"webhook_id\":").append(json.writeValueAsString(settings.webhookId()))
                    // PayPal checks the event as it was sent, so the raw body is embedded unchanged.
                    .append(",\"webhook_event\":").append(rawBody).append('}');
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException(impossible);
        }
        try {
            JsonNode reply = send("verify webhook", () -> paypal.post().uri("/v1/notifications/verify-webhook-signature")
                    .headers(h -> {
                        h.setBearerAuth(token());
                        h.setContentType(MediaType.APPLICATION_JSON);
                    })
                    .body(request.toString()).retrieve().body(String.class));
            return "SUCCESS".equals(reply.path("verification_status").asText());
        } catch (PspRejected rejected) {
            log.warn("PayPal refused the webhook verification request: {}", rejected.failure().code());
            return false;
        }
    }

    // ------------------------------------------------------------------ mapping

    private CaptureResult fromOrder(JsonNode order) {
        String payer = order.path("payer").path("payer_id").asText("");
        CaptureResult result = fromOrderCaptures(order);
        return payer.isBlank() ? result : result.withPayer(payer);
    }

    private CaptureResult fromOrderCaptures(JsonNode order) {
        JsonNode captures = order.path("purchase_units").path(0).path("payments").path("captures");
        if (captures.isArray() && !captures.isEmpty()) {
            return fromCapture(captures.get(0));
        }
        String status = order.path("status").asText("");
        if (status.equals("APPROVED") || status.equals("PAYER_ACTION_REQUIRED") || status.equals("CREATED")) {
            return CaptureResult.notApproved();
        }
        return CaptureResult.unresolved(null);
    }

    /** Capture status of Payments v2: only {@code COMPLETED} is a success. */
    private CaptureResult fromCapture(JsonNode capture) {
        String id = capture.path("id").asText(null);
        String reason = capture.path("status_details").path("reason").asText(null);
        return switch (capture.path("status").asText("")) {
            case "COMPLETED" -> {
                JsonNode amount = capture.path("amount");
                String currency = amount.path("currency_code").asText();
                try {
                    yield CaptureResult.completed(id, minor(amount.path("value").asText(), currency), currency,
                            instant(capture.path("create_time").asText(null)));
                } catch (RuntimeException unreadableAmount) {
                    // A completed capture with an amount we cannot read is reconciled, never ignored.
                    yield CaptureResult.unresolved(id);
                }
            }
            case "PENDING" -> CaptureResult.pending(id);
            case "DECLINED" -> CaptureResult.failed(id, reason == null ? FailureCause.CAPTURE_DECLINED
                    : FailureCause.paypal(reason));
            case "FAILED" -> CaptureResult.failed(id, reason == null ? FailureCause.CAPTURE_FAILED
                    : FailureCause.paypal(reason));
            // REFUNDED, PARTIALLY_REFUNDED or a new value: money moved in a way pay-now does not expect.
            default -> CaptureResult.unresolved(id);
        };
    }

    private static URI approveLink(JsonNode order) {
        URI fallback = null;
        for (JsonNode link : order.path("links")) {
            String rel = link.path("rel").asText();
            if (rel.equals("payer-action") || rel.equals("approve")) {
                try {
                    URI uri = URI.create(link.path("href").asText());
                    if ("https".equals(uri.getScheme()) && uri.getHost() != null) {
                        if (rel.equals("payer-action")) {
                            return uri;
                        }
                        fallback = uri;
                    }
                } catch (IllegalArgumentException ignored) {
                    // not a usable link
                }
            }
        }
        return fallback;
    }

    /** A PayPal Currency Exchange quote: {@code rate} units of the quote currency per 1 unit of the base currency. */
    public record ExchangeRate(BigDecimal rate, String fxId, Instant expiresAt) {
    }

    /**
     * {@code POST /v2/pricing/quote-exchange-rates} for one pair, without an amount. The account needs an FX
     * pricing contract with PayPal; without one PayPal answers {@code 422 CONTRACT_NOT_FOUND} ({@link PspRejected}).
     */
    public ExchangeRate quoteExchangeRate(String baseCurrency, String quoteCurrency) {
        ObjectNode body = json.createObjectNode();
        body.putArray("quote_items").addObject()
                .put("base_currency", baseCurrency)
                .put("quote_currency", quoteCurrency);
        JsonNode reply = send("quote exchange rate", () -> paypal.post().uri("/v2/pricing/quote-exchange-rates")
                .headers(h -> {
                    h.setBearerAuth(token());
                    h.setContentType(MediaType.APPLICATION_JSON);
                })
                .body(body.toString()).retrieve().body(String.class));
        JsonNode quote = reply.path("exchange_rate_quotes").path(0);
        BigDecimal rate;
        try {
            rate = new BigDecimal(quote.path("exchange_rate").asText(""));
        } catch (NumberFormatException unreadable) {
            throw new PspUnavailable("PayPal exchange rate reply has no exchange_rate", unreadable);
        }
        if (rate.signum() <= 0) {
            throw new PspUnavailable("PayPal exchange rate is not positive", null);
        }
        String fxId = quote.path("fx_id").textValue();
        if (fxId == null || fxId.isBlank() || fxId.length() > 4000) {
            throw new PspUnavailable("PayPal exchange rate reply has no usable fx_id", null);
        }
        // PayPal may omit the seconds ("2026-12-29T15:00Z"); ISO offset date-times allow that.
        String expiry = quote.path("expiry_time").asText("");
        Instant expiresAt;
        try {
            expiresAt = OffsetDateTime.parse(expiry).toInstant();
        } catch (RuntimeException unreadable) {
            throw new PspUnavailable("PayPal exchange rate expiry is invalid", unreadable);
        }
        return new ExchangeRate(rate, fxId, expiresAt);
    }

    static String decimal(long minor, String currency) {
        return BigDecimal.valueOf(minor, Currency.getInstance(currency).getDefaultFractionDigits()).toPlainString();
    }

    static long minor(String value, String currency) {
        return new BigDecimal(value).movePointRight(Currency.getInstance(currency).getDefaultFractionDigits())
                .longValueExact();
    }

    private Instant instant(String value) {
        try {
            return value == null ? clock.instant() : Instant.parse(value);
        } catch (RuntimeException unreadable) {
            return clock.instant();
        }
    }

    // ------------------------------------------------------------------ HTTP

    private JsonNode get(String path, String id) {
        return send("read " + path, () -> paypal.get().uri(path, id)
                .headers(h -> h.setBearerAuth(token())).retrieve().body(String.class));
    }

    private void write(HttpHeaders headers, String requestId) {
        headers.setBearerAuth(token());
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("PayPal-Request-Id", requestId);
    }

    /** Client-credentials token, cached until one minute before it expires. */
    private synchronized String token() {
        if (accessToken != null && clock.instant().isBefore(tokenExpiresAt)) {
            return accessToken;
        }
        if (!configured()) {
            throw new PspUnavailable("PayPal credentials are not configured", null);
        }
        String basic = Base64.getEncoder().encodeToString(
                (settings.clientId() + ":" + settings.clientSecret()).getBytes(StandardCharsets.UTF_8));
        LinkedMultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        JsonNode reply;
        try {
            reply = send("get token", () -> paypal.post().uri("/v1/oauth2/token")
                    .header(HttpHeaders.AUTHORIZATION, "Basic " + basic)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form).retrieve().body(String.class));
        } catch (PspRejected misconfigured) {
            // A refused token is our configuration problem, never the customer's payment outcome.
            throw new PspUnavailable("PayPal refused the client credentials: " + misconfigured.failure().code(),
                    misconfigured);
        }
        String token = reply.path("access_token").asText("");
        if (token.isBlank()) {
            throw new PspUnavailable("PayPal token reply has no access_token", null);
        }
        accessToken = token;
        tokenExpiresAt = clock.instant().plusSeconds(Math.max(0, reply.path("expires_in").asLong(0) - 60));
        return token;
    }

    private synchronized void forgetToken() {
        accessToken = null;
    }

    private record SourceToken(String value, Instant expiresAt) {
    }

    /** Tokens of providers' own apps (RETURN_PAYOUT), keyed by client ID; never the merchant token. */
    private final Map<String, SourceToken> sourceTokens = new java.util.concurrent.ConcurrentHashMap<>();

    /** Client-credentials token of a provider's app, cached like the merchant token. */
    private String sourceToken(SourceCredentials source) {
        SourceToken cached = sourceTokens.get(source.clientId());
        if (cached != null && clock.instant().isBefore(cached.expiresAt())) {
            return cached.value();
        }
        String basic = Base64.getEncoder().encodeToString(
                (source.clientId() + ":" + source.clientSecret()).getBytes(StandardCharsets.UTF_8));
        LinkedMultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        JsonNode reply;
        try {
            reply = send("get source token", () -> paypal.post().uri("/v1/oauth2/token")
                    .header(HttpHeaders.AUTHORIZATION, "Basic " + basic)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form).retrieve().body(String.class));
        } catch (PspRejected | PspUnavailable refused) {
            throw new SourceUnavailable("No PayPal token for the provider's source account", refused);
        }
        String token = reply.path("access_token").asText("");
        if (token.isBlank()) {
            throw new SourceUnavailable("PayPal source token reply has no access_token", null);
        }
        sourceTokens.put(source.clientId(), new SourceToken(token,
                clock.instant().plusSeconds(Math.max(0, reply.path("expires_in").asLong(0) - 60))));
        return token;
    }

    private void forgetSourceToken(SourceCredentials source) {
        sourceTokens.remove(source.clientId());
    }

    private interface Call {
        String run();
    }

    /**
     * Runs one PayPal call. Connection problems, timeouts, 5xx, 429 and our own authentication problems are
     * {@link PspUnavailable}; any other 4xx is a definitive {@link PspRejected} carrying PayPal's issue code.
     */
    private JsonNode send(String what, Call call) {
        return send(what, false, call);
    }

    /** As {@link #send(String, Call)}; with {@code conflictIsPending}, a 409 is also {@link PspUnavailable}. */
    private JsonNode send(String what, boolean conflictIsPending, Call call) {
        String body;
        try {
            body = call.run();
        } catch (RestClientResponseException response) {
            HttpStatusCode status = response.getStatusCode();
            if (status.value() == 401) {
                forgetToken();
            }
            if (status.is5xxServerError() || status.value() == 401 || status.value() == 403
                    || status.value() == 429 || (conflictIsPending && status.value() == 409)) {
                throw new PspUnavailable("PayPal " + what + " answered " + status.value(), response);
            }
            throw new PspRejected(FailureCause.paypal(issue(response.getResponseBodyAsString())));
        } catch (ResourceAccessException unreachable) {
            throw new PspUnavailable("PayPal " + what + " got no answer", unreachable);
        } catch (RestClientException other) {
            throw new PspUnavailable("PayPal " + what + " failed", other);
        }
        try {
            return json.readTree(body == null ? "{}" : body);
        } catch (JsonProcessingException unreadable) {
            throw new PspUnavailable("PayPal " + what + " sent unreadable JSON", unreadable);
        }
    }

    /** {@code details[0].issue}, else {@code name} ({@code INVALID_REQUEST}, {@code RESOURCE_NOT_FOUND}). */
    private String issue(String body) {
        try {
            JsonNode error = json.readTree(body);
            String issue = error.path("details").path(0).path("issue").asText("");
            return issue.isBlank() ? error.path("name").asText("PAYPAL_REQUEST_REJECTED") : issue;
        } catch (Exception unreadable) {
            return "PAYPAL_REQUEST_REJECTED";
        }
    }
}
