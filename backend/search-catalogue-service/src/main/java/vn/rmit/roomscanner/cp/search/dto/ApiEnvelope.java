package vn.rmit.roomscanner.cp.search.dto;

/** Common CP REST success wrapper. */
public record ApiEnvelope<T>(T data) {
}
