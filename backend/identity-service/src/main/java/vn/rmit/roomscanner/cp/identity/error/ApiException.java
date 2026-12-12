package vn.rmit.roomscanner.cp.identity.error;

import java.util.List;

import org.springframework.http.HttpStatus;

public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final boolean retryable;
    private final List<ErrorResponse.FieldError> fieldErrors;

    public ApiException(HttpStatus status, String code, String message, boolean retryable,
            List<ErrorResponse.FieldError> fieldErrors) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryable = retryable;
        this.fieldErrors = fieldErrors;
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

    public HttpStatus status() {
        return status;
    }

    public ErrorResponse toResponse() {
        return new ErrorResponse(new ErrorResponse.Body(code, getMessage(), retryable, fieldErrors));
    }
}
