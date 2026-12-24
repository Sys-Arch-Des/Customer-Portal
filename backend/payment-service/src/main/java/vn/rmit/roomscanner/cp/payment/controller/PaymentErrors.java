package vn.rmit.roomscanner.cp.payment.controller;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import vn.rmit.roomscanner.cp.payment.domain.PaymentException;
import vn.rmit.roomscanner.cp.payment.dto.Payments.ApiError;
import vn.rmit.roomscanner.cp.payment.dto.Payments.ErrorEnvelope;
import vn.rmit.roomscanner.cp.payment.dto.Payments.FieldError;

/** Error envelope of contract §1.2. Retryable 503 responses carry {@code Retry-After: 10}, as the Gateway does. */
@RestControllerAdvice(assignableTypes = {PaymentController.class, InternalPaymentController.class,
        PayPalCallbackController.class, PaymentAttemptController.class})
public class PaymentErrors {

    private static final Logger log = LoggerFactory.getLogger(PaymentErrors.class);

    @ExceptionHandler(PaymentException.class)
    ResponseEntity<ErrorEnvelope> payment(PaymentException error) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(error.status());
        if (error.retryable()) {
            response.header(HttpHeaders.RETRY_AFTER, "10");
        }
        return response.body(new ErrorEnvelope(new ApiError(error.code(), error.getMessage(), error.retryable(),
                error.fieldErrors().stream().map(f -> new FieldError(f.field(), f.message())).toList())));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, HttpMediaTypeNotSupportedException.class})
    ResponseEntity<ErrorEnvelope> unreadable() {
        return payment(PaymentException.invalid("body", "Send a JSON body with the documented fields."));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ErrorEnvelope> parameter(MethodArgumentTypeMismatchException error) {
        return payment(PaymentException.invalid(error.getName(), "Invalid value."));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<ErrorEnvelope> database(RuntimeException error) {
        log.warn("Payment database unavailable: {}", error.getMessage());
        return payment(PaymentException.unavailable("SERVICE_UNAVAILABLE",
                "Payments are temporarily unavailable. Try again in a moment."));
    }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<ErrorEnvelope> unexpected(RuntimeException error) {
        log.error("Unexpected payment failure", error);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(new ErrorEnvelope(
                new ApiError("INTERNAL_ERROR", "Something went wrong. Try again.", false, List.of())));
    }
}
