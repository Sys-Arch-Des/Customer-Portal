package vn.rmit.roomscanner.cp.rating.service;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.rating.domain.ReviewException;
import vn.rmit.roomscanner.cp.rating.dto.Reviews.*;

@Component
public class ReviewRules {
    private static final int MAX_COMMENT_CODE_POINTS = 20_000;
    private static final Pattern WORD = Pattern.compile("(?U)\\S+");
    private final JdbcClient directory;

    public ReviewRules(JdbcClient directory) {
        this.directory = directory;
    }

    public Options options(Category category, int stars) {
        if (stars < 1 || stars > 5) throw ReviewException.invalid();
        String group = stars <= 2 ? "1-2" : stars == 3 ? "3" : "4-5";
        var choices = directory.sql("""
                SELECT option_id, label FROM feedback_option
                WHERE category = ? AND star_group = ? ORDER BY option_id
                """).params(category.name(), group).query(Option.class).list();
        return new Options(category, group, choices);
    }

    public void validate(String comment, List<Score> ratings) {
        // A single unbroken word must still fit in an individual CP-03 reply.
        if (comment != null && comment.codePointCount(0, comment.length()) > MAX_COMMENT_CODE_POINTS) {
            throw new ReviewException(422, "VALIDATION_ERROR", "Limit the comment to 20,000 characters.");
        }
        if (comment != null && (comment.indexOf(0) >= 0 || WORD.matcher(comment).results().limit(1001).count() > 1000)) {
            throw ReviewException.invalid();
        }
        if (ratings == null) return;
        var seen = EnumSet.noneOf(Category.class);
        for (Score score : ratings) {
            var ids = score.selectedOptionIds();
            if (!seen.add(score.category()) || new HashSet<>(ids).size() != ids.size()) {
                throw ReviewException.invalid();
            }
            if (!ids.isEmpty() && !options(score.category(), score.score()).options().stream()
                    .map(Option::optionId).toList().containsAll(ids)) {
                throw ReviewException.invalid();
            }
        }
    }
}
