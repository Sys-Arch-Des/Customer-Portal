package vn.rmit.roomscanner.cp.payment;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import vn.rmit.roomscanner.cp.messaging.*;

/** Translate domain requests for the pre-existing in-process peer simulators in the test suite only. */
@org.springframework.stereotype.Component
@org.springframework.context.annotation.Primary
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "cp.payment.booking.base-url")
class PeerFixture implements InternalCalls {
    private final RestClient client;
    private final EnvelopeCodec codec = new EnvelopeCodec();

    PeerFixture(@org.springframework.beans.factory.annotation.Value("${cp.payment.booking.base-url}") String base) {
        var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setReadTimeout(2000);
        client = RestClient.builder().baseUrl(base).requestFactory(factory).build();
    }

    public Result call(KafkaOperation op, String key, Object payload) {
        JsonNode data = codec.toTree(payload);
        try {
            ResponseEntity<JsonNode> response;
            String url = op == QUOTE ? "/internal/v1/booking-quotes/" : "/internal/v1/booking-orders/";
            String suffix = op == BINDING ? "/binding?bookingId={id}" : "?customerId={id}";
            response = client.get().uri(url + "{key}" + suffix, key,
                    data.path(op == BINDING ? "bookingId" : "customerId").asText()).retrieve().toEntity(JsonNode.class);
            return new Result(response.getStatusCode().value(), response.getBody());
        } catch (RestClientResponseException error) {
            JsonNode body;
            try {
                body = EnvelopeCodec.defaultMapper().readTree(error.getResponseBodyAsByteArray());
            } catch (java.io.IOException unreadable) {
                body = codec.toTree(java.util.Map.of());
            }
            return new Result(error.getStatusCode().value(), body);
        }
    }
}
