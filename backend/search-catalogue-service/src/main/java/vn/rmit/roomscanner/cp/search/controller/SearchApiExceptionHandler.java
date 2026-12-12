package vn.rmit.roomscanner.cp.search.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import jakarta.validation.ConstraintViolationException;
import vn.rmit.roomscanner.cp.search.dto.ApiError;
import vn.rmit.roomscanner.cp.search.dto.ApiErrorEnvelope;
import vn.rmit.roomscanner.cp.search.service.SearchApiException;

/** Keeps REST failures in the CP contract's error envelope. */
@RestControllerAdvice
public class SearchApiExceptionHandler {

    @ExceptionHandler(SearchApiException.class)
    public ResponseEntity<ApiErrorEnvelope> searchError(SearchApiException exception) {
        return ResponseEntity.status(exception.status()).body(new ApiErrorEnvelope(new ApiError(exception.code(),
                exception.getMessage(), exception.retryable())));
    }

    @ExceptionHandler({BindException.class, MethodArgumentNotValidException.class, ConstraintViolationException.class,
            MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class,
            HandlerMethodValidationException.class})
    public ResponseEntity<ApiErrorEnvelope> invalidRequest(Exception exception) {
        String message = exception instanceof BindException bindException
                ? bindException.getBindingResult().getAllErrors().stream()
                        .map(error -> error.getDefaultMessage()).filter(java.util.Objects::nonNull)
                        .findFirst().orElse("Request parameters are invalid.")
                : "Request parameters are invalid.";
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(new ApiErrorEnvelope(
                new ApiError("VALIDATION_ERROR", message, false)));
    }
}
