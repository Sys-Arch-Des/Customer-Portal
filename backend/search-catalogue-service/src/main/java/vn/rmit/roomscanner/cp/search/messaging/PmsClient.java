package vn.rmit.roomscanner.cp.search.messaging;

import java.util.Map;
import java.util.concurrent.CompletionStage;
import com.fasterxml.jackson.databind.JsonNode;

public interface PmsClient {
    CompletionStage<JsonNode> request(String operation, Map<String, Object> payload);
}
