package vn.rmit.roomscanner.cp.rating.domain;

public class ReviewException extends RuntimeException {
    public final int status;
    public final String code;

    public ReviewException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static ReviewException invalid() {
        return new ReviewException(400, "VALIDATION_ERROR", "Check the review fields and try again.");
    }

    public static ReviewException notFound() {
        return new ReviewException(404, "REVIEW_NOT_FOUND", "Review not found.");
    }
}
