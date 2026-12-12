package vn.rmit.roomscanner.cp.search.dto;

/** Common CP REST error body. */
public record ApiError(String code, String message, boolean retryable) {
}
