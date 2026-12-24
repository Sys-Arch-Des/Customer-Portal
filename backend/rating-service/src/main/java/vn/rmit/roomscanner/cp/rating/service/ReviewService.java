package vn.rmit.roomscanner.cp.rating.service;

import java.util.List;

import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.rating.domain.ReviewException;
import vn.rmit.roomscanner.cp.rating.dto.Reviews.*;
import vn.rmit.roomscanner.cp.rating.repository.ReviewRepository;

@Service
public class ReviewService {
    private final ReviewRepository reviews;
    private final BookingEligibility eligibility;
    private final ReviewRules rules;

    public ReviewService(ReviewRepository reviews, BookingEligibility eligibility, ReviewRules rules) {
        this.reviews = reviews;
        this.eligibility = eligibility;
        this.rules = rules;
    }

    public Options options(Category category, int stars) {
        return rules.options(category, stars);
    }

    public Page<PublicReview> provider(String platform, String provider, String cursor, int limit) {
        return reviews.provider(platform, provider, cursor, limit);
    }

    public Written create(String customer, String platform, String provider, Create input) {
        rules.validate(input.comment(), input.categoryRatings());
        var stay = eligibility.require(input.sourceBookingId(), customer, platform, provider);
        return reviews.create(stay, input);
    }

    public List<StayKey> activeStays(ReviewLookup lookup) {
        return reviews.activeStays(lookup);
    }

    public Page<OwnReview> mine(String customer, String cursor, int limit) {
        return reviews.mine(customer, cursor, limit);
    }

    public Written edit(String customer, String id, Patch patch) {
        if (patch.overall == null && !patch.hasComment() && patch.categoryRatings == null) {
            throw ReviewException.invalid();
        }
        rules.validate(patch.comment(), patch.categoryRatings);
        return reviews.edit(customer, id, patch);
    }

    public void archive(String customer, String id) {
        reviews.archive(customer, id);
    }
}
