package vn.rmit.roomscanner.cp.gateway.web;

import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Controlled 503 when the login circuit is open or no healthy instance exists (BE-U07, CP-LOGIN-U06). */
@RestController
public class FallbackController {

    @RequestMapping("/fallback/unavailable")
    public ResponseEntity<Map<String, Object>> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "10")
                .body(Map.of("error", Map.of(
                        "code", "SERVICE_UNAVAILABLE",
                        "message", "The service is temporarily unavailable. Please try again shortly.",
                        "retryable", true)));
    }
}
