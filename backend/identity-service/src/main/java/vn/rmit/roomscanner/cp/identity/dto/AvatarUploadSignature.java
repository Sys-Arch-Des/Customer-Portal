package vn.rmit.roomscanner.cp.identity.dto;

public record AvatarUploadSignature(String uploadUrl, String apiKey, long timestamp, String signature,
        String publicId, String transformation, String allowedFormats, boolean overwrite, boolean invalidate,
        long maxBytes) {
}