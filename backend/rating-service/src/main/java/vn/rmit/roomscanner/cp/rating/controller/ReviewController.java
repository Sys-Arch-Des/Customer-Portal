package vn.rmit.roomscanner.cp.rating.controller;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import vn.rmit.roomscanner.cp.rating.domain.ReviewException;
import vn.rmit.roomscanner.cp.rating.dto.Reviews.*;
import vn.rmit.roomscanner.cp.rating.service.ReviewService;

@RestController
@RequestMapping("/api/v1")
public class ReviewController {
    private final ReviewService reviews;

    public ReviewController(ReviewService reviews) {
        this.reviews = reviews;
    }

    public record Response<T>(T data) {}

    // The gateway strips untrusted identity headers before injecting the verified JWE claims.
    private String customer(HttpHeaders headers) {
        String id = headers.getFirst("X-User-Id");
        if (id == null || id.isBlank()) throw new ReviewException(401, "UNAUTHORIZED", "Sign in to continue.");
        if (!"CUSTOMER".equals(headers.getFirst("X-User-Role"))) {
            throw new ReviewException(403, "FORBIDDEN", "A customer account is required.");
        }
        return id;
    }

    @GetMapping("/review-options")
    public Response<Options> options(@RequestParam Category category, @RequestParam int stars) {
        return new Response<>(reviews.options(category, stars));
    }

    @GetMapping("/providers/{providerId}/reviews")
    public Response<Page<PublicReview>> provider(@PathVariable @NotBlank @Size(max = 255) String providerId,
            @RequestParam(defaultValue = "platform-14") @NotBlank @Size(max = 255) String platformId,
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "10") int limit) {
        return new Response<>(reviews.provider(platformId, providerId, cursor, limit));
    }

    @PostMapping("/providers/{providerId}/reviews")
    @ResponseStatus(HttpStatus.CREATED)
    public Response<Written> create(@RequestHeader HttpHeaders headers,
            @PathVariable @NotBlank @Size(max = 255) String providerId,
            @RequestParam(defaultValue = "platform-14") @NotBlank @Size(max = 255) String platformId,
            @Valid @RequestBody Create input) {
        return new Response<>(reviews.create(customer(headers), platformId, providerId, input));
    }

    @GetMapping("/reviews/me")
    public Response<Page<OwnReview>> mine(@RequestHeader HttpHeaders headers,
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "10") int limit) {
        return new Response<>(reviews.mine(customer(headers), cursor, limit));
    }

    @PatchMapping("/reviews/{id}")
    public Response<Written> patch(@RequestHeader HttpHeaders headers, @PathVariable String id,
            @Valid @RequestBody Patch patch) {
        return new Response<>(reviews.edit(customer(headers), id, patch));
    }

    @DeleteMapping("/reviews/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void archive(@RequestHeader HttpHeaders headers, @PathVariable String id) {
        reviews.archive(customer(headers), id);
    }
}
