package vn.rmit.roomscanner.cp.messaging;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;

/** A reply carries either {@code data} or {@code error}, never both (API contract §1.3). */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ReplyPayload<T>(T data, ReplyError error) {

    public static <T> ReplyPayload<T> ok(T data) {
        return new ReplyPayload<>(data, null);
    }

    public static <T> ReplyPayload<T> failed(ReplyError error) {
        return new ReplyPayload<>(null, error);
    }

    /** Not serialised: on the wire the presence of {@code error} is the signal. */
    @JsonIgnore
    public boolean isError() {
        return error != null;
    }
}
