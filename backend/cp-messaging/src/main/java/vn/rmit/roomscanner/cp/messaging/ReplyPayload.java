package vn.rmit.roomscanner.cp.messaging;

/** A reply carries either {@code data} or {@code error}, never both (API contract §1.3). */
public record ReplyPayload<T>(T data, ReplyError error) {

    public static <T> ReplyPayload<T> ok(T data) {
        return new ReplyPayload<>(data, null);
    }

    public static <T> ReplyPayload<T> failed(ReplyError error) {
        return new ReplyPayload<>(null, error);
    }

    public boolean isError() {
        return error != null;
    }
}
