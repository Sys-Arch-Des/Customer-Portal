package vn.rmit.roomscanner.cp.membership.controller;

import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import vn.rmit.roomscanner.cp.membership.domain.MembershipException;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.Envelope;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.MembershipView;
import vn.rmit.roomscanner.cp.membership.service.MembershipService;

//Membership API. Requests arrive through the Gateway, which injects the verified customer. */
@RestController
@RequestMapping("/api/v1/memberships")
public class MembershipController {
    private final MembershipService memberships;

    public MembershipController(MembershipService memberships) {
        this.memberships = memberships;
    }

    //HTTP-09: the caller's own membership
    @GetMapping("/me")
    public Envelope<MembershipView> me(@RequestHeader HttpHeaders headers) {
        return new Envelope<>(memberships.current(customer(headers)));
    }

    //The Gateway strips client identity headers and injects the verified JWE claims
    private static UUID customer(HttpHeaders headers) {
        String id = headers.getFirst("X-User-Id");
        if (id == null || id.isBlank()) {
            throw unauthorized();
        }
        if (!"CUSTOMER".equals(headers.getFirst("X-User-Role"))) {
            throw new MembershipException(HttpStatus.FORBIDDEN, "FORBIDDEN", "A customer account is required.");
        }
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException invalid) {
            throw unauthorized();
        }
    }

    private static MembershipException unauthorized() {
        return new MembershipException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Sign in to continue.");
    }
}
