package vn.rmit.roomscanner.cp.booking.domain;

import java.util.List;

import org.springframework.http.HttpStatus;

/** A request outcome with a stable error code (API contract §1.2). 503 responses are retryable. */
public class BookingException extends RuntimeException {

    public record FieldError(String field, String message) {
    }

    private final HttpStatus status;
    private final String code;
    private final List<FieldError> fieldErrors;

    public BookingException(HttpStatus status, String code, String message) {
        this(status, code, message, List.of());
    }

    public BookingException(HttpStatus status, String code, String message, List<FieldError> fieldErrors) {
        super(message);
        this.status = status;
        this.code = code;
        this.fieldErrors = List.copyOf(fieldErrors);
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

    public List<FieldError> fieldErrors() {
        return fieldErrors;
    }

    public static BookingException invalid(String field, String message) {
        return new BookingException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Check the highlighted fields.",
                List.of(new FieldError(field, message)));
    }

    /** A well-formed request whose values break a business rule: 422 VALIDATION_ERROR (CP contract D25). */
    public static BookingException unprocessable(String field, String message) {
        return new BookingException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR", "Check the highlighted fields.",
                List.of(new FieldError(field, message)));
    }

    public static BookingException unavailable(String code, String message) {
        return new BookingException(HttpStatus.SERVICE_UNAVAILABLE, code, message);
    }
}
