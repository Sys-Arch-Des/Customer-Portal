package vn.rmit.roomscanner.cp.membership.controller;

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

import vn.rmit.roomscanner.cp.membership.domain.MembershipException;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.ApiError;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.ErrorEnvelope;

// Error envelope of contract §1.2. Retryable 503 responses carry {@code Retry-After: 10}, as the Gateway does.
@RestControllerAdvice(assignableTypes = MembershipController.class)
public class MembershipErrors {

    private static final Logger log = LoggerFactory.getLogger(MembershipErrors.class);

    @ExceptionHandler(MembershipException.class)
    ResponseEntity<ErrorEnvelope> membership(MembershipException error) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(error.status());
        if (error.retryable()) {
            response.header(HttpHeaders.RETRY_AFTER, "10");
        }
        return response.body(new ErrorEnvelope(new ApiError(error.code(), error.getMessage(), error.retryable())));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, HttpMediaTypeNotSupportedException.class})
    ResponseEntity<ErrorEnvelope> unreadable() {
        return membership(new MembershipException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                "Send a JSON body with paymentProvider."));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<ErrorEnvelope> database(RuntimeException error) {
        log.warn("Membership database unavailable: {}", error.getMessage());
        return membership(new MembershipException(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE",
                "Memberships are temporarily unavailable. Try again in a moment."));
    }
}
