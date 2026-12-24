package vn.rmit.roomscanner.cp.notification.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import vn.rmit.roomscanner.cp.notification.domain.NotificationException;
import vn.rmit.roomscanner.cp.notification.dto.Inbox.ApiError;
import vn.rmit.roomscanner.cp.notification.dto.Inbox.ErrorEnvelope;

@RestControllerAdvice(assignableTypes = NotificationController.class)
public class NotificationErrors {
    private static final Logger log = LoggerFactory.getLogger(NotificationErrors.class);

    @ExceptionHandler(NotificationException.class)
    ResponseEntity<ErrorEnvelope> notification(NotificationException error) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(error.status());
        if (error.retryable()) {
            response.header(HttpHeaders.RETRY_AFTER, "10");
        }
        return response.body(new ErrorEnvelope(new ApiError(error.code(), error.getMessage(), error.retryable())));
    }

    /** A limit that is not a number or an ID that is not a UUID. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ErrorEnvelope> mismatch(MethodArgumentTypeMismatchException error) {
        return notification(new NotificationException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                error.getName() + " is not valid."));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<ErrorEnvelope> database(RuntimeException error) {
        log.warn("Notification database unavailable: {}", error.getMessage());
        return notification(new NotificationException(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE",
                "Notifications are temporarily unavailable. Try again in a moment."));
    }
}
