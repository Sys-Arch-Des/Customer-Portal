package vn.rmit.roomscanner.cp.rating.controller;

import java.util.List;

import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import vn.rmit.roomscanner.cp.rating.dto.Reviews.ReviewLookup;
import vn.rmit.roomscanner.cp.rating.dto.Reviews.StayKey;
import vn.rmit.roomscanner.cp.rating.service.ReviewService;

/** Internal only. Booking supplies the authenticated customer and one HTTP-20 page of candidates. */
@RestController
public class InternalReviewController {
    private final ReviewService reviews;

    public InternalReviewController(ReviewService reviews) {
        this.reviews = reviews;
    }

    @PostMapping("/internal/v1/reviews/active-stays")
    public List<StayKey> activeStays(@Valid @RequestBody ReviewLookup lookup) {
        return reviews.activeStays(lookup);
    }
}
