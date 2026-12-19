package vn.rmit.roomscanner.cp.payment.domain;

import java.util.List;

import org.springframework.http.HttpStatus;

/** A request outcome with a stable error code (API contract §1.2). 503 responses are retryable. */
public class PaymentException extends RuntimeException {

    public record FieldError(String field, String message) {
    }

    private final HttpStatus status;
    private final String code;
    private final List<FieldError> fieldErrors;

    public PaymentException(HttpStatus status, String code, String message) {
        this(status, code, message, List.of());
    }

    public PaymentException(HttpStatus status, String code, String message, List<FieldError> fieldErrors) {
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

    public static PaymentException invalid(String field, String message) {
        return new PaymentException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Check the highlighted fields.",
                List.of(new FieldError(field, message)));
    }

    public static PaymentException unavailable(String code, String message) {
        return new PaymentException(HttpStatus.SERVICE_UNAVAILABLE, code, message);
    }

    public static PaymentException notFound() {
        return new PaymentException(HttpStatus.NOT_FOUND, "PAYMENT_NOT_FOUND", "We couldn't find this payment.");
    }
}
