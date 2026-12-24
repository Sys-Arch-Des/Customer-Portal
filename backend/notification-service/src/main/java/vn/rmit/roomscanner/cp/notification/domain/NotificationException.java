package vn.rmit.roomscanner.cp.notification.domain;

import org.springframework.http.HttpStatus;

//A request outcome with a stable error code (API contract §1.2). 503 responses are retryable.
public class NotificationException extends RuntimeException{
    private final HttpStatus status;
    private final String code;

    public NotificationException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public boolean retryable() {
        return status == HttpStatus.SERVICE_UNAVAILABLE;
    }
}
