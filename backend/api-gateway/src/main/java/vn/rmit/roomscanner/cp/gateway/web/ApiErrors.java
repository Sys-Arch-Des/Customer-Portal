package vn.rmit.roomscanner.cp.gateway.web;

import java.nio.charset.StandardCharsets;

import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.HttpHeaders;

import reactor.core.publisher.Mono;

public final class ApiErrors {

    private ApiErrors() {
    }

    public static Mono<Void> write(ServerHttpResponse response, HttpStatus status, String code, String message,
            boolean retryable) {
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String json = "{\"error\":{\"code\":\"" + code + "\",\"message\":\"" + message
                + "\",\"retryable\":" + retryable + "}}";
        DataBuffer buffer = response.bufferFactory().wrap(json.getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }

    public static Mono<Void> serviceUnavailable(ServerHttpResponse response) {
        response.getHeaders().set(HttpHeaders.RETRY_AFTER, "10");
        return write(response, HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE",
                "The service is temporarily unavailable. Please try again shortly.", true);
    }
}