package vn.rmit.roomscanner.cp.identity.error;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

public record ErrorResponse(Body error) {

    public record Body(String code, String message, boolean retryable,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<FieldError> fieldErrors) {
    }

    public record FieldError(String field, String message) {
    }
}