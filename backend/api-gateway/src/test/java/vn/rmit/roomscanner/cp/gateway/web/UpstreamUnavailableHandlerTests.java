package vn.rmit.roomscanner.cp.gateway.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.support.NotFoundException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ResponseStatusException;

class UpstreamUnavailableHandlerTests {
    private final UpstreamUnavailableHandler handler = new UpstreamUnavailableHandler();

    private static MockServerWebExchange exchange() {
        return MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/providers").build());
    }

    @Test
    void noInstanceInEurekaGivesOur503() {
        MockServerWebExchange exchange = exchange();
        handler.handle(exchange, NotFoundException.create(false, "Unable to find instance for search-catalogue-service"))
                .block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(exchange.getResponse().getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("10");
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("\"code\":\"SERVICE_UNAVAILABLE\"");
    }

    @Test
    void refusedConnectionToADeadInstanceGivesOur503() {
        MockServerWebExchange exchange = exchange();
        handler.handle(exchange, new IllegalStateException("routing failed", new ConnectException("Connection refused")))
                .block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void unresolvableHostOfARemovedInstanceGivesOur503() {
        MockServerWebExchange exchange = exchange();
        handler.handle(exchange, new IllegalStateException("routing failed", new UnknownHostException("identity-service")))
                .block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void stoppedContainerWithNoRouteToItsIpGivesOur503() {
        MockServerWebExchange exchange = exchange();
        handler.handle(exchange, new IllegalStateException("routing failed",
                new NoRouteToHostException("/172.18.0.15:8002"))).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void otherErrorsGoToTheDefaultHandler() {
        IllegalStateException bug = new IllegalStateException("bug");
        assertThatThrownBy(() -> handler.handle(exchange(), bug).block()).isSameAs(bug);

        ResponseStatusException notFound = new ResponseStatusException(HttpStatus.NOT_FOUND);
        assertThatThrownBy(() -> handler.handle(exchange(), notFound).block()).isSameAs(notFound);
    }
}
