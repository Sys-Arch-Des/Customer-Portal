package vn.rmit.roomscanner.cp.rating.dto;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class Reviews {
    private Reviews() {}

    public enum Category { SERVICE, FRIENDLINESS, ROOM }

    public record StayKey(@NotBlank @Size(max = 32) String platformId,
                          @NotBlank @Size(max = 64) String bookingId) {}
    public record ReviewLookup(@NotNull UUID customerId,
                               @NotNull @Size(min = 1, max = 50) List<@NotNull @Valid StayKey> stays) {}

    public record Option(String optionId, String label) {}
    public record Options(Category category, String starGroup, List<Option> options) {}
    public record Score(@NotNull Category category, @Min(1) @Max(5) int score,
                        @NotNull @Size(max = 2) List<@NotBlank String> selectedOptionIds) {}

    public static final class CommentText extends JsonDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_STRING)) {
                return context.reportInputMismatch(String.class, "Expected a text comment or null");
            }
            return parser.getText();
        }
    }

    public record Create(@NotBlank String sourceBookingId, @Min(1) @Max(5) int overall,
                         @JsonDeserialize(using = CommentText.class) String comment,
                         @Size(max = 3) List<@NotNull @Valid Score> categoryRatings) {}

    public static class Patch {
        @JsonSetter(nulls = Nulls.FAIL)
        @Min(1) @Max(5)
        public Integer overall;

        @JsonSetter(nulls = Nulls.FAIL)
        @Size(max = 3)
        public List<@NotNull @Valid Score> categoryRatings;

        private boolean commentPresent;
        private String comment;

        @JsonSetter
        @JsonDeserialize(using = CommentText.class)
        public void setComment(String value) {
            commentPresent = true;
            comment = value;
        }

        public boolean hasComment() { return commentPresent; }
        public String comment() { return comment; }
    }

    public record Written(String reviewId, String providerId, String sourceBookingId, int overall, Instant createdAt) {}
    public record PublicReview(String reviewId, String customerName, int overall, String comment, Instant createdAt) {}
    public record OwnReview(String reviewId, String providerId, String providerName, int overall, String comment,
                            Instant createdAt, List<Score> categoryRatings) {}
    public record Page<T>(List<T> items, String nextCursor) {}
}
