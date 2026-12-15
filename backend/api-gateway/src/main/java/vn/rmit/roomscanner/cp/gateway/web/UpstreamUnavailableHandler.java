package vn.rmit.roomscanner.cp.gateway.web;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebExceptionHandler;

import reactor.core.publisher.Mono;
import reactor.netty.http.client.PrematureCloseException;

@Component
@Order(-2)
public class UpstreamUnavailableHandler implements WebExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(UpstreamUnavailableHandler.class);

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        if (exchange.getResponse().isCommitted() || !isUpstreamUnavailable(ex)) {
            return Mono.error(ex);
        }
        log.warn("No healthy instance for {}: {}", exchange.getRequest().getPath(), ex.getMessage());
        return ApiErrors.serviceUnavailable(exchange.getResponse());
    }

    static boolean isUpstreamUnavailable(Throwable ex) {
        if (ex instanceof ResponseStatusException rse && rse.getStatusCode().value() == 503) {
            return true;
        }
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof ConnectException || t instanceof NoRouteToHostException
                    || t instanceof UnknownHostException || t instanceof PrematureCloseException){
                return true;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }
}
