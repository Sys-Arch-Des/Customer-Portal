package vn.rmit.roomscanner.cp.identity.error;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.http.HttpStatus;

public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final boolean retryable;
    private final List<ErrorResponse.FieldError> fieldErrors;
    private final Instant lockedUntil;

    public ApiException(HttpStatus status, String code, String message, boolean retryable,
            List<ErrorResponse.FieldError> fieldErrors) {
        this(status, code, message, retryable, fieldErrors, null);
    }

    private ApiException(HttpStatus status, String code, String message, boolean retryable,
            List<ErrorResponse.FieldError> fieldErrors, Instant lockedUntil) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryable = retryable;
        this.fieldErrors = fieldErrors;
        this.lockedUntil = lockedUntil;
    }

    public static ApiException fieldError(HttpStatus status, String code, String field, String message) {
        return new ApiException(status, code, message, false, List.of(new ErrorResponse.FieldError(field, message)));
    }

    public static ApiException of(HttpStatus status, String code, String message) {
        return new ApiException(status, code, message, false, List.of());
    }

    public static ApiException unavailable(String message) {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TEMPORARILY_UNAVAILABLE", message, true, List.of());
    }

    //423 is the same for a real account and an unknown identifier (no account enumeration)
    public static ApiException locked(Instant lockedUntil) {
        return new ApiException(HttpStatus.LOCKED, "ACCOUNT_LOCKED", "Account temporarily locked", false, List.of(),
                lockedUntil);
    }

    public HttpStatus status() {
        return status;
    }

    public Optional<Long> retryAfterSeconds() {
        if (lockedUntil == null) {
            return Optional.empty();
        }
        long millis = Duration.between(Instant.now(), lockedUntil).toMillis();
        return Optional.of(Math.max(1, (millis + 999) / 1000));
    }

    public ErrorResponse toResponse() {
        return new ErrorResponse(new ErrorResponse.Body(code, getMessage(), retryable, fieldErrors, lockedUntil));
    }
}