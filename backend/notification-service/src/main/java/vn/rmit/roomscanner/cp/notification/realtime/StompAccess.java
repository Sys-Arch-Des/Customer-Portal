package vn.rmit.roomscanner.cp.notification.realtime;

import java.security.Principal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.notification.realtime.AccessTokens.Access;

/* Rules for frames from clients: CONNECT needs a customer's access token, SUBSCRIBE is limited to the customer's
 * own queues, and clients never send messages. A refused frame gets an ERROR and the connection closes.
 */
@Component
public class StompAccess implements ChannelInterceptor{
    private static final Logger log = LoggerFactory.getLogger(StompAccess.class);
    private static final String OWN_QUEUES = "/user/queue/";

    private final AccessTokens tokens;
    private final LiveConnections connections;

    public StompAccess(AccessTokens tokens, LiveConnections connections) {
        this.tokens = tokens;
        this.connections = connections;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor frame = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (frame == null || frame.getCommand() == null) {
            return message; // heartbeat
        }
        StompCommand command = frame.getCommand();
        if (command == StompCommand.CONNECT || command == StompCommand.STOMP) {
            connect(frame);
        } else if (command == StompCommand.SUBSCRIBE) {
            String destination = frame.getDestination();
            if (frame.getUser() == null || destination == null || !destination.startsWith(OWN_QUEUES)) {
                throw new MessageDeliveryException("Subscribe to your own queues only.");
            }
        } else if (command == StompCommand.SEND) {
            throw new MessageDeliveryException("Clients cannot send messages.");
        }
        return message;
    }

    private void connect(StompHeaderAccessor frame) {
        Access access = tokens.read(bearer(frame.getFirstNativeHeader("Authorization")))
                .filter(a -> "CUSTOMER".equals(a.role()))
                .orElseThrow(() -> new MessageDeliveryException("Sign in to continue."));
        if (revoked(access)) {
            throw new MessageDeliveryException("Sign in to continue.");
        }
        String customerId = access.userId().toString();
        Principal user = () -> customerId;
        frame.setUser(user);
        connections.signedIn(frame.getSessionId(), access);
    }

    // Fails closed like the Gateway: without Redis a logged-out token looks the same as a live one.
    private boolean revoked(Access access) {
        try {
            return tokens.isRevoked(access);
        } catch (RuntimeException e) {
            log.warn("Revocation Redis unavailable: {}", e.getClass().getSimpleName());
            return true;
        }
    }

    private static String bearer(String header) {
        return header != null && header.regionMatches(true, 0, "Bearer ", 0, 7) ? header.substring(7).trim() : null;
    }
}
