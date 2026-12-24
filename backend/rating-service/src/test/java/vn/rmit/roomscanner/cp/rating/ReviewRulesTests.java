package vn.rmit.roomscanner.cp.rating;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.OffsetDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import vn.rmit.roomscanner.cp.rating.domain.ReviewException;
import vn.rmit.roomscanner.cp.rating.dto.Reviews.Category;
import vn.rmit.roomscanner.cp.rating.dto.Reviews.Score;
import vn.rmit.roomscanner.cp.rating.service.BookingEligibility.Stay;
import vn.rmit.roomscanner.cp.rating.service.ReviewRules;

class ReviewRulesTests {
    private final ReviewRules rules = new ReviewRules(null);

    @Test
    void firstStayDayBeginsAtPropertyMidnight() {
        var start = OffsetDateTime.parse("2027-01-10T00:00:00+07:00");
        var stay = new Stay("c", "pp", "p", "Hotel", "APPROVED", "ELIGIBLE", start, 1);
        assertThatExceptionOfType(ReviewException.class)
                .isThrownBy(() -> stay.verify("c", "pp", "p", start.toInstant().minusNanos(1)))
                .withMessageContaining("not eligible");
        stay.verify("c", "pp", "p", start.toInstant());
        assertThatExceptionOfType(ReviewException.class)
                .isThrownBy(() -> stay.verify("c", "other", "p", start.toInstant()))
                .withMessageContaining("unavailable");
    }

    @Test
    void acceptsOneThousandTenLetterWords() {
        rules.validate("restaurant ".repeat(1_000).stripTrailing(), null);
    }

    @Test
    void rejectsASingleWordLargerThanAKafkaRecord() {
        String comment = "x".repeat(1_100_000);
        var error = assertThrows(ReviewException.class, () -> rules.validate(comment, null));
        assertThat(error.status).isEqualTo(422);
        assertThat(error.code).isEqualTo("VALIDATION_ERROR");
    }

    @Test
    void unicodeWordLimitAndRepeatedCategories() {
        String thousand = "tốt\u00a0".repeat(500) + "đẹp\n".repeat(500);
        rules.validate(thousand, List.of());
        assertThatExceptionOfType(ReviewException.class).isThrownBy(() -> rules.validate(thousand + "one", null));
        var room = new Score(Category.ROOM, 4, List.of());
        assertThatExceptionOfType(ReviewException.class).isThrownBy(() -> rules.validate(null, List.of(room, room)));
    }
}
