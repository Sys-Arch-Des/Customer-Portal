package vn.rmit.roomscanner.cp.rating.controller;

import java.util.Map;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import vn.rmit.roomscanner.cp.rating.domain.ReviewException;

@RestControllerAdvice(assignableTypes = {ReviewController.class, InternalReviewController.class})
public class ReviewErrors {
    public record Error(String code, String message, boolean retryable) {}

    @ExceptionHandler(ReviewException.class)
    ResponseEntity<Map<String, Error>> error(ReviewException ex) {
        boolean retryable = ex.status == 503;
        var response = ResponseEntity.status(ex.status);
        if (retryable) response.header(HttpHeaders.RETRY_AFTER, "10");
        return response.body(Map.of("error", new Error(ex.code, ex.getMessage(), retryable)));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class, HttpMessageNotReadableException.class,
            HandlerMethodValidationException.class})
    ResponseEntity<Map<String, Error>> invalid() {
        return error(ReviewException.invalid());
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<Map<String, Error>> unavailable() {
        return error(new ReviewException(503, "SERVICE_UNAVAILABLE", "Reviews are temporarily unavailable."));
    }
}
