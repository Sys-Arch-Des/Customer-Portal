package vn.rmit.roomscanner.cp.gateway.ratelimit;

import java.net.InetSocketAddress;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.support.ipresolver.XForwardedRemoteAddressResolver;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

@Component
public class ClientIpResolver {
    private final XForwardedRemoteAddressResolver resolver;

    public ClientIpResolver(@Value("${cp.gateway.trusted-proxy-hops:1}") int trustedProxyHops) {
        this.resolver = XForwardedRemoteAddressResolver.maxTrustedIndex(trustedProxyHops);
    }

    public String resolve(ServerWebExchange exchange) {
        InetSocketAddress address = resolver.resolve(exchange);
        if (address == null) {
            return "unknown";
        }
        return address.getHostString();
    }
}
