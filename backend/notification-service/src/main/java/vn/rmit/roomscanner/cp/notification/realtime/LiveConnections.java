package vn.rmit.roomscanner.cp.notification.realtime;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.handler.WebSocketHandlerDecoratorFactory;

import vn.rmit.roomscanner.cp.notification.realtime.AccessTokens.Access;

/* Open WebSocket connections. A socket would outlive its access token, so a connection is closed when the token
 * expires or its login session is revoked. The client then connects again with a fresh token.
 */
@Component
public class LiveConnections implements WebSocketHandlerDecoratorFactory, DisposableBean{
    private static final Logger log = LoggerFactory.getLogger(LiveConnections.class);

    private final Map<String, WebSocketSession> sockets = new ConcurrentHashMap<>();
    private final Map<String, Access> signedIn = new ConcurrentHashMap<>();
    private final ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
    private final AccessTokens tokens;

    public LiveConnections(AccessTokens tokens,
                           @Value("${cp.notification.live-check-interval:10s}") Duration checkInterval) {
        this.tokens = tokens;
        scheduler.setThreadNamePrefix("live-");
        scheduler.initialize();
        scheduler.scheduleWithFixedDelay(this::closeEnded, checkInterval);
    }

    // Also used for the STOMP heartbeats.
    public TaskScheduler scheduler() {
        return scheduler;
    }

    void signedIn(String socketId, Access access) {
        signedIn.put(socketId, access);
        if (!sockets.containsKey(socketId)) {
            signedIn.remove(socketId); // closed while it was connecting
        }
    }

    private void closeEnded() {
        signedIn.forEach((socketId, access) -> {
            if (!access.expiresAt().isAfter(Instant.now()) || revoked(access)) {
                close(socketId);
            }
        });
    }

    private boolean revoked(Access access) {
        try {
            return tokens.isRevoked(access);
        } catch (RuntimeException e) {
            log.warn("Revocation Redis unavailable: {}", e.getClass().getSimpleName());
            return false; // checked again on the next run, and the token expiry still ends the connection
        }
    }

    private void close(String socketId) {
        WebSocketSession socket = sockets.get(socketId);
        if (socket == null) {
            return;
        }
        try {
            socket.close(CloseStatus.POLICY_VIOLATION.withReason("Access token ended"));
        } catch (IOException e) {
            log.debug("Closing socket {} failed: {}", socketId, e.getMessage());
        }
    }

    @Override
    public WebSocketHandler decorate(WebSocketHandler handler) {
        return new WebSocketHandlerDecorator(handler) {
            @Override
            public void afterConnectionEstablished(WebSocketSession session) throws Exception {
                sockets.put(session.getId(), session);
                super.afterConnectionEstablished(session);
            }

            @Override
            public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
                sockets.remove(session.getId());
                signedIn.remove(session.getId());
                super.afterConnectionClosed(session, status);
            }
        };
    }

    @Override
    public void destroy() {
        scheduler.shutdown();
    }
}
