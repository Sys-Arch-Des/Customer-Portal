package vn.rmit.roomscanner.cp.booking;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import vn.rmit.roomscanner.cp.messaging.*;

/** Translate domain requests for the pre-existing in-process peer simulators in the test suite only. */
@org.springframework.stereotype.Component
@org.springframework.context.annotation.Primary
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "cp.booking.payment.base-url")
class PeerFixture implements InternalCalls {
    private final RestClient client;
    private final EnvelopeCodec codec = new EnvelopeCodec();

    PeerFixture(@org.springframework.beans.factory.annotation.Value("${cp.booking.payment.base-url}") String base) {
        var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setReadTimeout(2000);
        client = RestClient.builder().baseUrl(base).requestFactory(factory).build();
    }

    public Result call(KafkaOperation op, String key, Object payload) {
        JsonNode data = codec.toTree(payload);
        try {
            ResponseEntity<JsonNode> response;
            if (op == CONTACT) {
                response = client.get().uri("/internal/v1/customers/{id}/contact", key).retrieve().toEntity(JsonNode.class);
            } else {
                String url = "/internal/v1/booking-payments";
                if (op == REFUND) {
                    url += "/" + key + "/refunds";
                    data = data.path("request");
                }
                response = client.post().uri(url).contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .body(data).retrieve().toEntity(JsonNode.class);
            }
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
