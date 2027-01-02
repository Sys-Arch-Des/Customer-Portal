package vn.rmit.roomscanner.cp.payment;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Plays the PayPal REST API for the tests: OAuth, Orders v2 create/capture/authorize/show, Payments v2 capture show,
 * authorization capture/void/show (escrow, M2-41) and webhook verification. Writes honour {@code PayPal-Request-Id} the way PayPal does: the same ID returns the
 * first answer and never creates or captures twice.
 */
final class PayPalStub {

    enum Capture { COMPLETED, PENDING, DECLINED, INSTRUMENT_DECLINED, NOT_APPROVED, SLOW_COMPLETED, ERROR }

    /** Escrow authorize behaviour (M2-41). {@code SLOW}: PayPal authorizes, but CP's read timeout fires first. */
    enum Authorize { CREATED, PENDING, INSTRUMENT_DECLINED, NOT_APPROVED, ERROR, SLOW }

    static final String CLIENT_ID = "test-client";
    static final String CLIENT_SECRET = "test-secret";
    static final String WEBHOOK_ID = "WH-TEST";
    static final String VALID_SIGNATURE = "valid-signature";
    private static final String TOKEN = "test-token";
    /** The provider's own PayPal app (RETURN_SOURCE, M2-40): a second OAuth client with its own token. */
    static final String PROVIDER_CLIENT_ID = "provider-client-7Q2X";
    static final String PROVIDER_CLIENT_SECRET = "provider-secret-do-not-log-9f3k";
    private static final String PROVIDER_TOKEN = "provider-token";

    record Call(String method, String path, String requestId, String body) {
    }

    private final ObjectMapper json = new ObjectMapper();
    private final HttpServer server;
    private final AtomicInteger orders = new AtomicInteger();
    private final Map<String, String> createdByRequestId = new ConcurrentHashMap<>();
    private final Map<String, String> capturedByRequestId = new ConcurrentHashMap<>();
    private final Map<String, String> orderAmounts = new ConcurrentHashMap<>();
    private final Map<String, ObjectNode> captures = new ConcurrentHashMap<>();
    final List<Call> calls = new CopyOnWriteArrayList<>();
    volatile int createStatus = 201;
    volatile Capture capture = Capture.COMPLETED;
    volatile Authorize authorize = Authorize.CREATED;
    /** Void behaviour: {@code OK}, or {@code ERROR} (500, no answer). */
    volatile String voidBehaviour = "OK";
    /** Delays the next authorization read once, answering with the state PayPal holds after the delay. */
    volatile long authorizationReadDelayMillis = 0;
    volatile java.util.concurrent.CountDownLatch authorizationReadStarted = new java.util.concurrent.CountDownLatch(1);
    /** Order ID → intent of its create request. */
    final Map<String, String> intents = new ConcurrentHashMap<>();
    /** Authorization ID → authorization, as PayPal holds it. */
    final Map<String, ObjectNode> authorizations = new ConcurrentHashMap<>();
    private final Map<String, String> authorizedByRequestId = new ConcurrentHashMap<>();
    private final Map<String, String> capturedAuthorizationByRequestId = new ConcurrentHashMap<>();
    volatile long slowMillis = 1_500;
    volatile long tokenDelayMillis = 0;
    /** Refund behaviour: COMPLETED, PENDING, ERROR (500), IN_PROGRESS (409) or a PayPal issue code answered with 422. */
    volatile String refund = "COMPLETED";
    /** {@code GET /v2/payments/captures/{id}} answers 500, as during a PayPal outage. */
    volatile boolean captureReadsFail = false;
    private final Map<String, String> refundedByRequestId = new ConcurrentHashMap<>();
    /**
     * {@code POST /v2/pricing/quote-exchange-rates}: null answers {@code 422 CONTRACT_NOT_FOUND}, as the CP sandbox
     * account does (29 Dec 2026); otherwise this rate, {@code fxId} and {@code fxExpiry} for every pair.
     */
    volatile String fxRate = null;
    volatile String fxId = "FX-1";
    volatile String fxExpiry = "2099-01-01T00:00Z";
    /** {@code GET /vietcombank/pXML.aspx}: null answers 503, as when the bank is unreachable. */
    volatile String vietcombankXml = null;
    /** Orders whose capture and order replies omit {@code payer}, as for a payment stored before M2-40. */
    volatile boolean omitPayerInCapture = false;
    /**
     * Payout behaviour (M2-40): the item status GET answers for a new batch ({@code SUCCESS}, {@code PENDING},
     * {@code FAILED}, {@code UNCLAIMED}), or {@code TIMEOUT}: the batch is created with item {@code SUCCESS} but the
     * reply comes after CP's read timeout, or {@code FORBIDDEN}: 403 {@code NOT_AUTHORIZED}, as for a provider app
     * without the Payouts permission.
     */
    volatile String payout = "SUCCESS";
    /** When not 0, a POST whose sender_batch_id already has a batch is refused with this status and no link. */
    volatile int repeatRefusedStatus = 0;
    /** The provider app's OAuth answers 401 (a wrong or revoked client secret in Team 13's file). */
    volatile boolean providerTokenFails = false;
    private static final String NOT_AUTHORIZED = "{\"name\":\"NOT_AUTHORIZED\",\"message\":\"Authorization failed "
            + "due to insufficient permissions.\",\"details\":[{\"issue\":\"PERMISSION_DENIED\"}]}";
    private final AtomicInteger batches = new AtomicInteger();
    /** sender_batch_id → batch ID, and batch ID → batch, as PayPal keeps them. */
    final Map<String, String> batchBySender = new ConcurrentHashMap<>();
    final Map<String, ObjectNode> payoutBatches = new ConcurrentHashMap<>();
    private final Map<String, String> payoutByRequestId = new ConcurrentHashMap<>();

    PayPalStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", this::handle);
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.start();
    }

    String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    void reset() {
        calls.clear();
        createStatus = 201;
        capture = Capture.COMPLETED;
        authorize = Authorize.CREATED;
        voidBehaviour = "OK";
        authorizationReadDelayMillis = 0;
        authorizationReadStarted = new java.util.concurrent.CountDownLatch(1);
        tokenDelayMillis = 0;
        refund = "COMPLETED";
        captureReadsFail = false;
        fxRate = null;
        fxId = "FX-1";
        fxExpiry = "2099-01-01T00:00Z";
        vietcombankXml = null;
        omitPayerInCapture = false;
        payout = "SUCCESS";
        repeatRefusedStatus = 0;
        providerTokenFails = false;
    }

    static String payerOf(String orderId) {
        return "PAYER" + orderId.replaceAll("[^0-9]", "");
    }

    /** Changes the item status PayPal shows for a batch, as when a payout settles. */
    void settlePayout(String batchId, String itemStatus) {
        ((ObjectNode) payoutBatches.get(batchId).path("items").get(0)).put("transaction_status", itemStatus);
    }

    long count(String method, String pathPrefix) {
        return calls.stream().filter(c -> c.method().equals(method) && c.path().startsWith(pathPrefix)).count();
    }

    /** Changes an authorization PayPal already holds, as when a pending one settles. */
    void settleAuthorization(String authorizationId, String status) {
        authorizations.get(authorizationId).put("status", status);
    }

    /** Changes a capture PayPal already holds, as when a pending capture settles. */
    void settleCapture(String captureId, String status) {
        captures.get(captureId).put("status", status);
    }

    /**
     * PayPal now holds a {@code COMPLETED} capture {@code CAP-<orderId>} for the order's amount, although CP's own
     * capture call for it was declined: the charge CP must still find (contract §8.4).
     */
    String completeCapture(String orderId) {
        return putCapture("CAP-" + orderId, orderId, "COMPLETED", orderAmounts.get(orderId));
    }

    /** Stores a capture as PayPal shows it under {@code GET /v2/payments/captures/{id}}. */
    String putCapture(String captureId, String orderId, String status, String value) {
        ObjectNode captureNode = json.createObjectNode().put("id", captureId).put("status", status);
        captureNode.putObject("amount").put("currency_code", "USD").put("value", value);
        captureNode.put("create_time", "2026-12-19T05:00:00Z");
        captureNode.putObject("supplementary_data").putObject("related_ids").put("order_id", orderId);
        captures.put(captureId, captureNode);
        return captureId;
    }

    private void handle(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String requestId = exchange.getRequestHeaders().getFirst("PayPal-Request-Id");
        calls.add(new Call(method, path, requestId, body));
        try {
            if (path.equals("/vietcombank/pXML.aspx")) {
                String xml = vietcombankXml;
                send(exchange, xml == null ? 503 : 200, xml == null ? "<error/>" : xml);
                return;
            }
            if (path.equals("/v1/oauth2/token")) {
                String expected = "Basic " + Base64.getEncoder().encodeToString(
                        (CLIENT_ID + ":" + CLIENT_SECRET).getBytes(StandardCharsets.UTF_8));
                String provider = "Basic " + Base64.getEncoder().encodeToString(
                        (PROVIDER_CLIENT_ID + ":" + PROVIDER_CLIENT_SECRET).getBytes(StandardCharsets.UTF_8));
                String given = exchange.getRequestHeaders().getFirst("Authorization");
                if (providerTokenFails && provider.equals(given)) {
                    send(exchange, 401, "{\"error\":\"invalid_client\"}");
                    return;
                }
                if (provider.equals(given) && body.contains("grant_type=client_credentials")) {
                    send(exchange, 200, "{\"access_token\":\"" + PROVIDER_TOKEN
                            + "\",\"token_type\":\"Bearer\",\"expires_in\":32400}");
                    return;
                }
                if (!expected.equals(given) || !body.contains("grant_type=client_credentials")) {
                    send(exchange, 401, "{\"error\":\"invalid_client\"}");
                    return;
                }
                if (tokenDelayMillis > 0) {
                    Thread.sleep(tokenDelayMillis);   // a slow OAuth refresh
                }
                send(exchange, 200, "{\"access_token\":\"" + TOKEN + "\",\"token_type\":\"Bearer\",\"expires_in\":32400}");
                return;
            }
            if (path.startsWith("/v1/payments/payouts-item/") && path.endsWith("/cancel")) {
                String batch = path.split("/")[4].substring("ITEM-".length());
                ObjectNode item = (ObjectNode) payoutBatches.get(batch).at("/items/0");
                item.put("transaction_status", "RETURNED");
                send(exchange, 200, item.toString());
                return;
            }
            if (path.startsWith("/v1/payments/payouts")) {
                boolean release = method.equals("POST") ? requestId.startsWith("rs-release-")
                        : payoutBatches.getOrDefault(path.substring("/v1/payments/payouts/".length()), json.createObjectNode())
                                .at("/batch_header/sender_batch_header/sender_batch_id").asText().startsWith("rs-release-");
                if (!("Bearer " + (release ? TOKEN : PROVIDER_TOKEN)).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    send(exchange, 401, "{\"name\":\"AUTHENTICATION_FAILURE\"}");
                } else if (method.equals("POST") && path.equals("/v1/payments/payouts")) {
                    createPayout(exchange, requestId, body);
                } else if (method.equals("GET")) {
                    ObjectNode batch = payoutBatches.get(path.substring("/v1/payments/payouts/".length()));
                    send(exchange, batch == null ? 404 : 200, batch == null
                            ? "{\"name\":\"RESOURCE_NOT_FOUND\"}" : batch.toString());
                } else {
                    send(exchange, 404, "{\"name\":\"RESOURCE_NOT_FOUND\"}");
                }
                return;
            }
            if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                send(exchange, 401, "{\"name\":\"AUTHENTICATION_FAILURE\"}");
                return;
            }
            if (method.equals("POST") && path.equals("/v2/checkout/orders")) {
                createOrder(exchange, requestId, body);
            } else if (method.equals("POST") && path.matches("/v2/checkout/orders/[^/]+/authorize")) {
                authorizeOrder(exchange, requestId, path.split("/")[4]);
            } else if (method.equals("POST") && path.matches("/v2/payments/authorizations/[^/]+/capture")) {
                captureAuthorization(exchange, requestId, path.split("/")[4], body);
            } else if (method.equals("POST") && path.matches("/v2/payments/authorizations/[^/]+/void")) {
                voidAuthorization(exchange, path.split("/")[4]);
            } else if (method.equals("GET") && path.startsWith("/v2/payments/authorizations/")) {
                long delay = authorizationReadDelayMillis;
                if (delay > 0) {
                    authorizationReadDelayMillis = 0;
                    authorizationReadStarted.countDown();
                    Thread.sleep(delay); // a slow read: it answers with PayPal's state after the delay
                }
                ObjectNode found = authorizations.get(path.substring("/v2/payments/authorizations/".length()));
                send(exchange, found == null ? 404 : 200, found == null ? "{\"name\":\"RESOURCE_NOT_FOUND\"}"
                        : found.toString());
            } else if (method.equals("POST") && path.matches("/v2/checkout/orders/[^/]+/capture")) {
                captureOrder(exchange, requestId, path.split("/")[4]);
            } else if (method.equals("POST") && path.matches("/v2/payments/captures/[^/]+/refund")) {
                refundCapture(exchange, requestId, path.split("/")[4]);
            } else if (method.equals("GET") && path.startsWith("/v2/payments/captures/") && captureReadsFail) {
                send(exchange, 500, "{\"name\":\"INTERNAL_SERVER_ERROR\"}");
            } else if (method.equals("GET") && path.startsWith("/v2/payments/captures/")) {
                ObjectNode found = captures.get(path.substring("/v2/payments/captures/".length()));
                send(exchange, found == null ? 404 : 200, found == null ? "{\"name\":\"RESOURCE_NOT_FOUND\"}"
                        : found.toString());
            } else if (method.equals("GET") && path.startsWith("/v2/checkout/orders/")) {
                String orderId = path.substring("/v2/checkout/orders/".length());
                ObjectNode captured = captures.get("CAP-" + orderId);
                if ("AUTHORIZE".equals(intents.get(orderId))) {
                    send(exchange, 200, escrowOrder(orderId).toString());
                    return;
                }
                String payer = ",\"payer\":{\"payer_id\":\"" + payerOf(orderId) + "\"}";
                send(exchange, 200, captured == null ? "{\"id\":\"" + orderId + "\",\"status\":\"APPROVED\""
                        + payer + "}"
                        : "{\"id\":\"" + orderId + "\",\"status\":\"COMPLETED\"" + payer + ",\"purchase_units\":[{"
                                + "\"payments\":{\"captures\":[" + captured + "]}}]}");
            } else if (method.equals("POST") && path.equals("/v2/pricing/quote-exchange-rates")) {
                JsonNode item = json.readTree(body).path("quote_items").path(0);
                if (fxRate == null) {
                    send(exchange, 422, "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":"
                            + "\"CONTRACT_NOT_FOUND\"}]}");
                } else {
                    send(exchange, 200, "{\"exchange_rate_quotes\":[{\"base_amount\":{\"currency_code\":\""
                            + item.path("base_currency").asText() + "\",\"value\":\"1.00\"},\"quote_amount\":"
                            + "{\"currency_code\":\"" + item.path("quote_currency").asText() + "\",\"value\":\""
                            + fxRate + "\"},\"exchange_rate\":\"" + fxRate + "\",\"fx_id\":\"" + fxId
                            + "\",\"expiry_time\":\"" + fxExpiry + "\"}]}");
                }
            } else if (method.equals("POST") && path.equals("/v1/notifications/verify-webhook-signature")) {
                JsonNode request = json.readTree(body);
                boolean valid = VALID_SIGNATURE.equals(request.path("transmission_sig").asText())
                        && WEBHOOK_ID.equals(request.path("webhook_id").asText())
                        && request.path("webhook_event").isObject()
                        && !request.path("transmission_id").asText().isBlank();
                send(exchange, 200, "{\"verification_status\":\"" + (valid ? "SUCCESS" : "FAILURE") + "\"}");
            } else {
                send(exchange, 404, "{\"name\":\"RESOURCE_NOT_FOUND\"}");
            }
        } catch (Exception failure) {
            send(exchange, 500, "{\"name\":\"INTERNAL_SERVER_ERROR\"}");
        }
    }

    private void createOrder(HttpExchange exchange, String requestId, String body) throws IOException {
        if (createStatus >= 500) {
            send(exchange, createStatus, "{\"name\":\"INTERNAL_SERVER_ERROR\"}");
            return;
        }
        if (createStatus == 422) {
            send(exchange, 422, "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":\"PAYEE_ACCOUNT_RESTRICTED\"}]}");
            return;
        }
        String orderId = createdByRequestId.computeIfAbsent(requestId, id -> "ORDER-" + orders.incrementAndGet());
        JsonNode request = json.readTree(body);
        orderAmounts.put(orderId, request.path("purchase_units").path(0).path("amount").path("value").asText());
        intents.put(orderId, request.path("intent").asText());
        send(exchange, 200, "{\"id\":\"" + orderId + "\",\"status\":\"PAYER_ACTION_REQUIRED\",\"links\":["
                + "{\"href\":\"https://api-m.sandbox.paypal.com/v2/checkout/orders/" + orderId + "\",\"rel\":\"self\"},"
                + "{\"href\":\"https://www.sandbox.paypal.com/checkoutnow?token=" + orderId
                + "\",\"rel\":\"payer-action\",\"method\":\"GET\"}]}");
    }

    private void captureOrder(HttpExchange exchange, String requestId, String orderId)
            throws IOException, InterruptedException {
        String replay = capturedByRequestId.get(requestId);
        if (replay != null) {
            send(exchange, 201, replay);
            return;
        }
        Capture behaviour = capture;
        switch (behaviour) {
            case NOT_APPROVED -> send(exchange, 422,
                    "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":\"ORDER_NOT_APPROVED\"}]}");
            case INSTRUMENT_DECLINED -> send(exchange, 422,
                    "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":\"INSTRUMENT_DECLINED\"}]}");
            case ERROR -> send(exchange, 500, "{\"name\":\"INTERNAL_SERVER_ERROR\"}");
            default -> {
                String status = switch (behaviour) {
                    case PENDING -> "PENDING";
                    case DECLINED -> "DECLINED";
                    default -> "COMPLETED";
                };
                ObjectNode captureNode = json.createObjectNode().put("id", "CAP-" + orderId).put("status", status);
                captureNode.putObject("amount").put("currency_code", "USD").put("value", orderAmounts.get(orderId));
                captureNode.put("create_time", "2026-12-19T05:00:00Z");
                captureNode.putObject("supplementary_data").putObject("related_ids").put("order_id", orderId);
                if (behaviour == Capture.PENDING) {
                    captureNode.putObject("status_details").put("reason", "PENDING_REVIEW");
                }
                captures.put("CAP-" + orderId, captureNode);
                String payer = omitPayerInCapture ? ""
                        : ",\"payer\":{\"payer_id\":\"" + payerOf(orderId) + "\"}";
                String reply = "{\"id\":\"" + orderId + "\",\"status\":\"COMPLETED\"" + payer
                        + ",\"purchase_units\":[{\"payments\":{\"captures\":[" + captureNode + "]}}]}";
                capturedByRequestId.put(requestId, reply);
                if (behaviour == Capture.SLOW_COMPLETED) {
                    // PayPal captured, but CP's read timeout fires first.
                    Thread.sleep(slowMillis);
                }
                send(exchange, 201, reply);
            }
        }
    }

    /** An AUTHORIZE order as {@code GET /v2/checkout/orders/{id}} shows it: its authorization and any capture. */
    private ObjectNode escrowOrder(String orderId) {
        ObjectNode authorization = authorizations.get("AUTH-" + orderId);
        ObjectNode order = json.createObjectNode().put("id", orderId)
                .put("status", authorization == null ? "APPROVED" : "COMPLETED");
        order.putObject("payer").put("payer_id", payerOf(orderId));
        if (authorization != null) {
            ObjectNode payments = order.putArray("purchase_units").addObject().putObject("payments");
            payments.putArray("authorizations").add(authorization);
            ObjectNode captured = captures.get("CAP-" + orderId);
            if (captured != null) {
                payments.putArray("captures").add(captured);
            }
        }
        return order;
    }

    private void authorizeOrder(HttpExchange exchange, String requestId, String orderId)
            throws IOException, InterruptedException {
        String replay = authorizedByRequestId.get(requestId);
        if (replay != null) {
            send(exchange, 201, replay);
            return;
        }
        Authorize behaviour = authorize;
        switch (behaviour) {
            case NOT_APPROVED -> send(exchange, 422,
                    "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":\"ORDER_NOT_APPROVED\"}]}");
            case INSTRUMENT_DECLINED -> send(exchange, 422,
                    "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":\"INSTRUMENT_DECLINED\"}]}");
            case ERROR -> send(exchange, 500, "{\"name\":\"INTERNAL_SERVER_ERROR\"}");
            default -> {
                if (authorizations.containsKey("AUTH-" + orderId)) {
                    send(exchange, 422, "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":"
                            + "\"ORDER_ALREADY_AUTHORIZED\"}]}");
                    return;
                }
                ObjectNode authorization = json.createObjectNode().put("id", "AUTH-" + orderId)
                        .put("status", behaviour == Authorize.PENDING ? "PENDING" : "CREATED");
                authorization.putObject("amount").put("currency_code", "USD").put("value", orderAmounts.get(orderId));
                authorization.put("expiration_time", "2027-01-30T05:00:00Z");
                authorization.putObject("supplementary_data").putObject("related_ids").put("order_id", orderId);
                authorizations.put("AUTH-" + orderId, authorization);
                String reply = escrowOrder(orderId).toString();
                authorizedByRequestId.put(requestId, reply);
                if (behaviour == Authorize.SLOW) {
                    Thread.sleep(slowMillis); // PayPal authorized, but CP's read timeout fires first
                }
                send(exchange, 201, reply);
            }
        }
    }

    private void captureAuthorization(HttpExchange exchange, String requestId, String authorizationId, String body)
            throws IOException, InterruptedException {
        String replay = capturedAuthorizationByRequestId.get(requestId);
        if (replay != null) {
            send(exchange, 201, replay);
            return;
        }
        ObjectNode authorization = authorizations.get(authorizationId);
        if (authorization == null) {
            send(exchange, 404, "{\"name\":\"RESOURCE_NOT_FOUND\"}");
            return;
        }
        String state = authorization.path("status").asText();
        if (state.equals("VOIDED")) {
            send(exchange, 422, "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":\"AUTHORIZATION_VOIDED\"}]}");
            return;
        }
        if (state.equals("CAPTURED")) {
            send(exchange, 422, "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":"
                    + "\"AUTHORIZATION_ALREADY_CAPTURED\"}]}");
            return;
        }
        String orderId = authorization.path("supplementary_data").path("related_ids").path("order_id").asText();
        Capture behaviour = capture;
        switch (behaviour) {
            case INSTRUMENT_DECLINED -> send(exchange, 422,
                    "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":\"INSTRUMENT_DECLINED\"}]}");
            case ERROR -> send(exchange, 500, "{\"name\":\"INTERNAL_SERVER_ERROR\"}");
            default -> {
                JsonNode request = json.readTree(body);
                String status = switch (behaviour) {
                    case PENDING -> "PENDING";
                    case DECLINED -> "DECLINED";
                    default -> "COMPLETED";
                };
                ObjectNode captureNode = json.createObjectNode().put("id", "CAP-" + orderId).put("status", status);
                captureNode.set("amount", request.path("amount"));
                captureNode.put("final_capture", request.path("final_capture").asBoolean());
                captureNode.put("create_time", "2026-12-19T05:00:00Z");
                captureNode.putObject("supplementary_data").putObject("related_ids").put("order_id", orderId)
                        .put("authorization_id", authorizationId);
                if (behaviour == Capture.PENDING) {
                    captureNode.putObject("status_details").put("reason", "PENDING_REVIEW");
                }
                captures.put("CAP-" + orderId, captureNode);
                if (!status.equals("DECLINED")) {
                    authorization.put("status", "CAPTURED");
                }
                String reply = captureNode.toString();
                capturedAuthorizationByRequestId.put(requestId, reply);
                if (behaviour == Capture.SLOW_COMPLETED) {
                    Thread.sleep(slowMillis); // PayPal captured, but CP's read timeout fires first
                }
                send(exchange, 201, reply);
            }
        }
    }

    private void voidAuthorization(HttpExchange exchange, String authorizationId) throws IOException {
        if (voidBehaviour.equals("ERROR")) {
            send(exchange, 500, "{\"name\":\"INTERNAL_SERVER_ERROR\"}");
            return;
        }
        ObjectNode authorization = authorizations.get(authorizationId);
        if (authorization == null) {
            send(exchange, 404, "{\"name\":\"RESOURCE_NOT_FOUND\"}");
            return;
        }
        if (authorization.path("status").asText().equals("CAPTURED")) {
            send(exchange, 422, "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":"
                    + "\"AUTHORIZATION_ALREADY_CAPTURED\"}]}");
            return;
        }
        authorization.put("status", "VOIDED");
        exchange.sendResponseHeaders(204, -1);
        exchange.close();
    }

    private void refundCapture(HttpExchange exchange, String requestId, String captureId) throws IOException {
        String replay = refundedByRequestId.get(requestId);
        if (replay != null) {
            send(exchange, 201, replay);
            return;
        }
        String behaviour = refund;
        if (behaviour.equals("ERROR")) {
            send(exchange, 500, "{\"name\":\"INTERNAL_SERVER_ERROR\"}");
            return;
        }
        if (behaviour.equals("IN_PROGRESS")) {
            send(exchange, 409, "{\"name\":\"RESOURCE_CONFLICT\",\"details\":[{\"issue\":\"PREVIOUS_REQUEST_IN_PROGRESS\"}]}");
            return;
        }
        if (!behaviour.equals("COMPLETED") && !behaviour.equals("PENDING")) {
            send(exchange, 422, "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":\"" + behaviour + "\"}]}");
            return;
        }
        String reply = "{\"id\":\"REF-" + captureId + "\",\"status\":\"" + behaviour + "\"}";
        if (behaviour.equals("COMPLETED")) {
            refundedByRequestId.put(requestId, reply); // PayPal replays a final refund for the same request ID
        }
        send(exchange, 201, reply);
    }

    /**
     * Payouts v1 create: the same PayPal-Request-Id replays the first reply; a reused sender_batch_id under another
     * request ID is refused with a link to the first batch, as PayPal documents.
     */
    private void createPayout(HttpExchange exchange, String requestId, String body)
            throws IOException, InterruptedException {
        JsonNode request = json.readTree(body);
        String sender = request.path("sender_batch_header").path("sender_batch_id").asText();
        if (repeatRefusedStatus > 0 && batchBySender.containsKey(sender)) {
            // A repeated POST refused without a link to the batch the first POST created.
            send(exchange, repeatRefusedStatus, repeatRefusedStatus == 403 ? NOT_AUTHORIZED
                    : "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":\"RECEIVER_UNREGISTERED\"}]}");
            return;
        }
        if (payout.equals("FORBIDDEN")) {
            send(exchange, 403, NOT_AUTHORIZED);
            return;
        }
        String replay = requestId == null ? null : payoutByRequestId.get(requestId);
        if (replay != null) {
            send(exchange, 201, replay);
            return;
        }
        String existing = batchBySender.get(sender);
        if (existing != null) {
            send(exchange, 400, "{\"name\":\"USER_BUSINESS_ERROR\",\"message\":\"User business error.\","
                    + "\"details\":[{\"field\":\"SENDER_BATCH_ID\",\"issue\":\"Batch with given sender_batch_id "
                    + "already exists\"}],\"links\":[{\"href\":\"" + url() + "/v1/payments/payouts/" + existing
                    + "\",\"rel\":\"self\",\"method\":\"GET\"}]}");
            return;
        }
        String behaviour = payout;
        String batchId = "BATCH-" + batches.incrementAndGet();
        batchBySender.put(sender, batchId);
        ObjectNode batch = json.createObjectNode();
        ObjectNode header = batch.putObject("batch_header").put("payout_batch_id", batchId)
                .put("batch_status", "SUCCESS");
        header.set("sender_batch_header", request.path("sender_batch_header"));
        JsonNode sent = request.path("items").path(0);
        ObjectNode item = batch.putArray("items").addObject().put("payout_item_id", "ITEM-" + batchId)
                .put("payout_batch_id", batchId)
                .put("transaction_status", behaviour.equals("TIMEOUT") ? "SUCCESS" : behaviour);
        item.set("payout_item", sent);
        if (behaviour.equals("FAILED")) {
            item.putObject("errors").put("name", "RECEIVER_UNREGISTERED").put("message", "Receiver is unregistered");
        }
        payoutBatches.put(batchId, batch);
        String reply = "{\"batch_header\":{\"payout_batch_id\":\"" + batchId + "\",\"batch_status\":\"PENDING\","
                + "\"sender_batch_header\":" + request.path("sender_batch_header") + "},\"links\":[{\"href\":\""
                + url() + "/v1/payments/payouts/" + batchId + "\",\"rel\":\"self\",\"method\":\"GET\"}]}";
        if (requestId != null) {
            payoutByRequestId.put(requestId, reply);
        }
        if (behaviour.equals("TIMEOUT")) {
            Thread.sleep(slowMillis); // PayPal created the batch, but CP's read timeout fires first
        }
        send(exchange, 201, reply);
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        try {
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        } catch (IOException clientGone) {
            // CP's timeout closed the connection first.
        }
    }

    void stop() {
        server.stop(0);
    }
}
