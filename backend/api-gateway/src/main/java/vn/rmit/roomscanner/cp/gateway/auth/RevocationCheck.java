package vn.rmit.roomscanner.cp.gateway.auth;

import reactor.core.publisher.Mono;

public interface  RevocationCheck {
    Mono<Boolean> isRevoked(String sessionId);
}
