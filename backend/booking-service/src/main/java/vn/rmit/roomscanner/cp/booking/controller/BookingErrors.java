package vn.rmit.roomscanner.cp.booking.controller;

import java.util.concurrent.CompletionException;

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

import vn.rmit.roomscanner.cp.booking.domain.BookingException;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.ApiError;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.ErrorEnvelope;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.FieldError;

/** Error envelope of contract §1.2. Retryable 503 responses carry {@code Retry-After: 10}, as the Gateway does. */
@RestControllerAdvice(assignableTypes = {BookingController.class, BookingDetailsController.class,
        InternalQuoteController.class, InternalOrderController.class})
public class BookingErrors {

    private static final Logger log = LoggerFactory.getLogger(BookingErrors.class);

    @ExceptionHandler(BookingException.class)
    ResponseEntity<ErrorEnvelope> booking(BookingException error) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(error.status());
        if (error.retryable()) {
            response.header(HttpHeaders.RETRY_AFTER, "10");
        }
        return response.body(new ErrorEnvelope(new ApiError(error.code(), error.getMessage(), error.retryable(),
                error.fieldErrors().stream().map(f -> new FieldError(f.field(), f.message())).toList())));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, HttpMediaTypeNotSupportedException.class})
    ResponseEntity<ErrorEnvelope> unreadable() {
        return booking(BookingException.invalid("body", "Send a JSON body with the documented fields."));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<ErrorEnvelope> database(RuntimeException error) {
        log.warn("Booking database unavailable: {}", error.getMessage());
        return booking(BookingException.unavailable("SERVICE_UNAVAILABLE",
                "Bookings are temporarily unavailable. Try again in a moment."));
    }

    /** Failures of the asynchronous HTTP-18 reach the advice wrapped by the future. */
    @ExceptionHandler(CompletionException.class)
    ResponseEntity<ErrorEnvelope> async(CompletionException wrapped) {
        Throwable cause = wrapped.getCause();
        if (cause instanceof BookingException error) {
            return booking(error);
        }
        if (cause instanceof DataAccessException || cause instanceof TransactionException) {
            return database((RuntimeException) cause);
        }
        log.error("Unexpected booking failure", cause);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(new ErrorEnvelope(
                new ApiError("INTERNAL_ERROR", "Something went wrong. Try again.", false, java.util.List.of())));
    }
}
