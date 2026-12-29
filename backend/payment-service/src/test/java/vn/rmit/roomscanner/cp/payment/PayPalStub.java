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
 * Plays the PayPal REST API for the tests: OAuth, Orders v2 create/capture/show, Payments v2 capture show and
 * webhook verification. Writes honour {@code PayPal-Request-Id} the way PayPal does: the same ID returns the
 * first answer and never creates or captures twice.
 */
final class PayPalStub {

    enum Capture { COMPLETED, PENDING, DECLINED, INSTRUMENT_DECLINED, NOT_APPROVED, SLOW_COMPLETED, ERROR }

    static final String CLIENT_ID = "test-client";
    static final String CLIENT_SECRET = "test-secret";
    static final String WEBHOOK_ID = "WH-TEST";
    static final String VALID_SIGNATURE = "valid-signature";
    private static final String TOKEN = "test-token";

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
        tokenDelayMillis = 0;
        refund = "COMPLETED";
        captureReadsFail = false;
        fxRate = null;
        fxId = "FX-1";
        fxExpiry = "2099-01-01T00:00Z";
        vietcombankXml = null;
    }

    long count(String method, String pathPrefix) {
        return calls.stream().filter(c -> c.method().equals(method) && c.path().startsWith(pathPrefix)).count();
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
                if (!expected.equals(exchange.getRequestHeaders().getFirst("Authorization"))
                        || !body.contains("grant_type=client_credentials")) {
                    send(exchange, 401, "{\"error\":\"invalid_client\"}");
                    return;
                }
                if (tokenDelayMillis > 0) {
                    Thread.sleep(tokenDelayMillis);   // a slow OAuth refresh
                }
                send(exchange, 200, "{\"access_token\":\"" + TOKEN + "\",\"token_type\":\"Bearer\",\"expires_in\":32400}");
                return;
            }
            if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                send(exchange, 401, "{\"name\":\"AUTHENTICATION_FAILURE\"}");
                return;
            }
            if (method.equals("POST") && path.equals("/v2/checkout/orders")) {
                createOrder(exchange, requestId, body);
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
                send(exchange, 200, captured == null ? "{\"id\":\"" + orderId + "\",\"status\":\"APPROVED\"}"
                        : "{\"id\":\"" + orderId + "\",\"status\":\"COMPLETED\",\"purchase_units\":[{"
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
                String reply = "{\"id\":\"" + orderId + "\",\"status\":\"COMPLETED\",\"purchase_units\":[{"
                        + "\"payments\":{\"captures\":[" + captureNode + "]}}]}";
                capturedByRequestId.put(requestId, reply);
                if (behaviour == Capture.SLOW_COMPLETED) {
                    // PayPal captured, but CP's read timeout fires first.
                    Thread.sleep(slowMillis);
                }
                send(exchange, 201, reply);
            }
        }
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
