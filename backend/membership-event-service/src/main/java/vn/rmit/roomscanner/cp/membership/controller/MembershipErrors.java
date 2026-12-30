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
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import vn.rmit.roomscanner.cp.membership.domain.MembershipException;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.ApiError;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.ErrorEnvelope;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.FieldError;

// Error envelope of contract §1.2. Retryable 503 responses carry Retry-After: 10, as the Gateway does.
@RestControllerAdvice(assignableTypes = {MembershipController.class, AdminEventController.class, EventController.class})
public class MembershipErrors {

    private static final Logger log = LoggerFactory.getLogger(MembershipErrors.class);

    @ExceptionHandler(MembershipException.class)
    ResponseEntity<ErrorEnvelope> membership(MembershipException error) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(error.status());
        if (error.retryable()) {
            response.header(HttpHeaders.RETRY_AFTER, "10");
        }
        return response.body(new ErrorEnvelope(new ApiError(error.code(), error.getMessage(), error.retryable(),
                error.problems().stream().map(p -> new FieldError(p.field(), p.message())).toList())));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, HttpMediaTypeNotSupportedException.class})
    ResponseEntity<ErrorEnvelope> unreadable() {
        return membership(new MembershipException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                "Send a JSON body with the documented fields."));
    }

    // The only typed path variable is eventId, so a malformed one names no event.
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ErrorEnvelope> malformedEventId() {
        return membership(MembershipException.eventNotFound());
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<ErrorEnvelope> database(RuntimeException error) {
        log.warn("Membership database unavailable: {}", error.getMessage());
        return membership(new MembershipException(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE",
                "This service is temporarily unavailable. Try again in a moment."));
    }
}
