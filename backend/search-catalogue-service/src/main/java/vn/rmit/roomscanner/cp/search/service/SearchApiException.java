package vn.rmit.roomscanner.cp.search.service;

import org.springframework.http.HttpStatus;

/** A mapped contract failure that can be returned using the CP REST error envelope. */
public class SearchApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final boolean retryable;

    public SearchApiException(HttpStatus status, String code, String message, boolean retryable) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryable = retryable;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public boolean retryable() {
        return retryable;
    }
}
