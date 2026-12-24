package vn.rmit.roomscanner.cp.rating.repository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** CP-02. Group scores on one shard without fetching comments, guests or individual review IDs. */
@Repository
public class RatingStatistics {
    public enum Metric { OVERALL, SERVICE, FRIENDLINESS, ROOM }
    public record Overall(BigDecimal average, long count) {}
    public record Preset(String optionId, String label, String starGroup, long count, BigDecimal percentage) {}
    public record Summary(BigDecimal average, long count, List<Preset> presetOptions) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Statistics(String providerId, Overall overall, Map<Metric, Summary> subcategories) {
        public Statistics select(List<Metric> metrics) {
            var selected = new EnumMap<Metric, Summary>(Metric.class);
            for (Metric metric : metrics) {
                if (metric != Metric.OVERALL) selected.put(metric, subcategories.get(metric));
            }
            return new Statistics(providerId, metrics.contains(Metric.OVERALL) ? overall : null, selected);
        }
    }

    private static final class Totals {
        long count;
        long sum;
        final Map<String, Long> groups = new HashMap<>();
        final Map<String, Long> selections = new HashMap<>();
        final List<Preset> presets = new ArrayList<>();

        void add(int score, String[] options, long n) {
            count += n;
            sum += n * score;
            groups.merge(score < 3 ? "1-2" : score == 3 ? "3" : "4-5", n, Long::sum);
            for (String option : options) selections.merge(option, n, Long::sum);
        }

        BigDecimal average() {
            return count == 0 ? null : ratio(sum, count);
        }

        void preset(String id, String label, String group) {
            long selected = selections.getOrDefault(id, 0L);
            long denominator = groups.getOrDefault(group, 0L);
            presets.add(new Preset(id, label, group, selected,
                    denominator == 0 ? BigDecimal.ZERO : ratio(100 * selected, denominator)));
        }

        private static BigDecimal ratio(long numerator, long denominator) {
            return BigDecimal.valueOf(numerator).divide(BigDecimal.valueOf(denominator), 2, RoundingMode.HALF_UP);
        }
    }

    private final ReviewShards shards;
    private final JdbcClient directory;

    public RatingStatistics(ReviewShards shards, JdbcClient directory) {
        this.shards = shards;
        this.directory = directory;
    }

    public Statistics forProvider(String platform, String provider) {
        var totals = new EnumMap<Metric, Totals>(Metric.class);
        for (Metric metric : Metric.values()) totals.put(metric, new Totals());
        // Count each category once per review, including empty selections (D8).
        shards.provider(platform, provider).db().sql("""
                WITH active AS (
                    SELECT overall, category_ratings FROM review WHERE platform_id = ? AND provider_id = ?
                ), scores AS (
                    SELECT 'OVERALL' AS metric, overall AS score, ARRAY[]::text[] AS options FROM active
                    UNION ALL
                    SELECT rating->>'category', (rating->>'score')::int,
                           ARRAY(SELECT jsonb_array_elements_text(rating->'selectedOptionIds'))
                    FROM active CROSS JOIN LATERAL jsonb_array_elements(category_ratings) AS rating
                )
                SELECT metric, score, options, count(*) AS n FROM scores GROUP BY metric, score, options
                """).params(platform, provider).query(rs -> {
                    totals.get(Metric.valueOf(rs.getString("metric"))).add(rs.getInt("score"),
                            (String[]) rs.getArray("options").getArray(), rs.getLong("n"));
                });
        directory.sql("SELECT category, option_id, label, star_group FROM feedback_option ORDER BY option_id")
                .query(rs -> {
                    totals.get(Metric.valueOf(rs.getString("category"))).preset(rs.getString("option_id"),
                            rs.getString("label"), rs.getString("star_group"));
                });
        Totals overall = totals.remove(Metric.OVERALL);
        var categories = new EnumMap<Metric, Summary>(Metric.class);
        totals.forEach((metric, t) -> categories.put(metric, new Summary(t.average(), t.count, t.presets)));
        return new Statistics(provider, new Overall(overall.average(), overall.count), categories);
    }
}
