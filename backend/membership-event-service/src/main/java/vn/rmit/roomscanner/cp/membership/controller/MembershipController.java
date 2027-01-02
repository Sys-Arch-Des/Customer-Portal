package vn.rmit.roomscanner.cp.membership.controller;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import vn.rmit.roomscanner.cp.membership.dto.Memberships.Envelope;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.MembershipView;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.PurchaseRequest;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.PurchaseView;
import vn.rmit.roomscanner.cp.membership.service.MembershipService;
import vn.rmit.roomscanner.cp.membership.service.PurchaseService;

// Membership API. Requests arrive through the Gateway, which injects the verified customer.
@RestController
@RequestMapping("/api/v1/memberships")
public class MembershipController {

    private final MembershipService memberships;
    private final PurchaseService purchases;

    public MembershipController(MembershipService memberships, PurchaseService purchases) {
        this.memberships = memberships;
        this.purchases = purchases;
    }

    // HTTP-09: the caller's own membership.
    @GetMapping("/me")
    public Envelope<MembershipView> me(@RequestHeader HttpHeaders headers) {
        return new Envelope<>(memberships.current(Caller.customer(headers)));
    }

    // HTTP-10: opens a PayPal checkout for one year of Premium, or returns the one that is still open.
    @PostMapping("/purchases")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Envelope<PurchaseView> purchase(@RequestHeader HttpHeaders headers,
                                           @RequestBody(required = false) PurchaseRequest request) {
        return new Envelope<>(purchases.start(Caller.customer(headers),
                request == null ? null : request.paymentProvider()));
    }
}
