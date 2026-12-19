package vn.rmit.roomscanner.cp.identity.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

public record SaveAvatarRequest(
        @NotBlank(message = "Upload the image again.") String publicId,
        @NotNull(message = "Upload the image again.") @Positive(message = "Upload the image again.") Long version,
        @NotBlank(message = "Use a JPEG, PNG or WebP image.")
        @Pattern(regexp = "jpg|png|webp", message = "Use a JPEG, PNG or WebP image.") String format,
        @NotBlank(message = "Upload the image again.")
        @Pattern(regexp = "[0-9a-fA-F]{40}", message = "Upload the image again.") String signature) {
}
