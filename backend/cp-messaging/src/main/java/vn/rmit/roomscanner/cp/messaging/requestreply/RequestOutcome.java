package vn.rmit.roomscanner.cp.messaging.requestreply;

import vn.rmit.roomscanner.cp.messaging.ReplyError;

/**
 * Result of one logical request (decision D1). Callers switch over the three cases:
 *
 * <pre>{@code
 * switch (outcome) {
 *     case RequestOutcome.Success<QuoteData> s -> ...      // definitive data reply
 *     case RequestOutcome.ErrorReply<QuoteData> e -> ...   // definitive error reply, see e.error().retryable()
 *     case RequestOutcome.Unknown<QuoteData> u -> ...      // every attempt timed out: reconcile, never reject
 * }
 * }</pre>
 */
public sealed interface RequestOutcome<T> {

    /** The logical request's correlationId, the same on every attempt. */
    String correlationId();

    /** How many attempts were published (1 to 1 + maxResends). */
    int attemptsSent();

    /** A reply carried {@code {"data": ...}}. {@code repliedAttempt} is the attempt the reply echoed. */
    record Success<T>(String correlationId, int attemptsSent, int repliedAttempt, T data)
            implements RequestOutcome<T> {
    }

    /** A reply carried {@code {"error": ...}}. This is a definitive answer from the other portal. */
    record ErrorReply<T>(String correlationId, int attemptsSent, int repliedAttempt, ReplyError error)
            implements RequestOutcome<T> {
    }

    /**
     * No reply within the timeout of the first send and every resend. The write may or may not have happened:
     * keep the order or payment open and reconcile it (for PP-04, with PP-06b). Never treat this as a rejection.
     */
    record Unknown<T>(String correlationId, int attemptsSent) implements RequestOutcome<T> {
    }
}
