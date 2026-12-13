package vn.rmit.roomscanner.cp.identity.error;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.http.HttpHeaders;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;

@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ErrorResponse> handleApi(ApiException e) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(e.status());
        e.retryAfterSeconds().ifPresent(seconds -> response.header(HttpHeaders.RETRY_AFTER, Long.toString(seconds)));
        return response.body(e.toResponse());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> handleInvalid(MethodArgumentNotValidException e) {
        List<ErrorResponse.FieldError> fields = e.getBindingResult().getFieldErrors().stream()
                .map(error -> new ErrorResponse.FieldError(error.getField(), error.getDefaultMessage()))
                .toList();
        return validation("Some fields are invalid.", fields);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> handleUnreadable(HttpMessageNotReadableException e) {
        Throwable cause = e.getCause();
        if (cause instanceof UnrecognizedPropertyException unknown) {
            return validation("The request contains a field that is not allowed.",
                    List.of(new ErrorResponse.FieldError(unknown.getPropertyName(), "This field is not allowed.")));
        }
        if (cause instanceof InvalidFormatException invalid && !invalid.getPath().isEmpty()) {
            return validation("Some fields are invalid.",
                    List.of(new ErrorResponse.FieldError(fieldName(invalid), "This value has the wrong format.")));
        }
        return validation("The request body is not valid JSON.", List.of());
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ErrorResponse> handleDatabase(DataAccessException e) {
        log.warn("Database error: {}", e.getClass().getSimpleName());
        ApiException unavailable = ApiException.unavailable("The service is temporarily unavailable. Try again.");
        return ResponseEntity.status(unavailable.status()).body(unavailable.toResponse());
    }

    private static ResponseEntity<ErrorResponse> validation(String message, List<ErrorResponse.FieldError> fields) {
        ApiException error = new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message, false, fields);
        return ResponseEntity.badRequest().body(error.toResponse());
    }

    private static String fieldName(JsonMappingException e) {
        return e.getPath().get(e.getPath().size() - 1).getFieldName();
    }
}
