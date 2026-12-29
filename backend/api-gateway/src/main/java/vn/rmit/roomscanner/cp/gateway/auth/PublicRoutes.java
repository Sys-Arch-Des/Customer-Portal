package vn.rmit.roomscanner.cp.gateway.auth;

import java.util.List;

import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

final class PublicRoutes {
    private record Rule(HttpMethod method, PathPattern pattern) {
    }

    private static final List<Rule> RULES = List.of(
        rule(HttpMethod.POST, "/api/v1/auth/register"),
            rule(HttpMethod.POST, "/api/v1/auth/activate"),
            rule(HttpMethod.POST, "/api/v1/auth/resend-activation"),
            rule(HttpMethod.POST, "/api/v1/auth/login"),
            rule(HttpMethod.POST, "/api/v1/auth/google/**"),
            rule(HttpMethod.POST, "/api/v1/auth/refresh"),
            rule(HttpMethod.POST, "/api/v1/auth/logout"),
            rule(HttpMethod.GET, "/api/v1/auth/countries"),

            rule(HttpMethod.GET, "/api/v1/providers"),
            rule(HttpMethod.GET, "/api/v1/providers/*/rooms"),
            rule(HttpMethod.GET, "/api/v1/rooms/*"),
            rule(HttpMethod.GET, "/api/v1/providers/*/reviews"),
            rule(HttpMethod.GET, "/api/v1/review-options"),
            // D28 display estimate next to search prices, shown before sign-in.
            rule(HttpMethod.GET, "/api/v1/payments/exchange-rates"),

            rule(null, "/api/v1/payment-callbacks/**"),

            rule(null, "/ws/**")
    );

    private PublicRoutes() {
    }

    private static Rule rule(HttpMethod method, String pattern) {
        return new Rule(method, PathPatternParser.defaultInstance.parse(pattern));
    }

    static boolean isPublic(ServerHttpRequest request) {
        if (HttpMethod.OPTIONS.equals(request.getMethod())) {
            return true; // CORS preflight carries no token
        }
        PathContainer path = request.getPath().pathWithinApplication();
        return RULES.stream().anyMatch(r -> (r.method() == null || r.method().equals(request.getMethod()))
                && r.pattern().matches(path));
    }
}
