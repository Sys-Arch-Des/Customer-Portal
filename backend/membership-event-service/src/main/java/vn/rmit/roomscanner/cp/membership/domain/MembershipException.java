package vn.rmit.roomscanner.cp.membership.domain;

import java.util.List;

import org.springframework.http.HttpStatus;

// A request outcome with a stable error code (API contract §1.2). 503 responses are retryable.
public class MembershipException extends RuntimeException {

    // One invalid field of a request body.
    public record FieldProblem(String field, String message) {
    }

    private final HttpStatus status;
    private final String code;
    private final List<FieldProblem> problems;

    public MembershipException(HttpStatus status, String code, String message) {
        this(status, code, message, List.of());
    }

    private MembershipException(HttpStatus status, String code, String message, List<FieldProblem> problems) {
        super(message);
        this.status = status;
        this.code = code;
        this.problems = List.copyOf(problems);
    }

    public static MembershipException invalid(List<FieldProblem> problems) {
        return new MembershipException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Check the highlighted fields.",
                problems);
    }

    public static MembershipException eventNotFound() {
        return new MembershipException(HttpStatus.NOT_FOUND, "EVENT_NOT_FOUND", "This event no longer exists.");
    }

    public static MembershipException premiumRequired() {
        return new MembershipException(HttpStatus.FORBIDDEN, "PREMIUM_REQUIRED",
                "Regional events are for Premium customers.");
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public List<FieldProblem> problems() {
        return problems;
    }

    public boolean retryable() {
        return status == HttpStatus.SERVICE_UNAVAILABLE;
    }
}