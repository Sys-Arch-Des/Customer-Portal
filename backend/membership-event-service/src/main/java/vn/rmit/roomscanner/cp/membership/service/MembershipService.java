package vn.rmit.roomscanner.cp.membership.service;

import java.time.Clock;
import java.util.UUID;

import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.membership.domain.Subscription;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.MembershipView;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.Money;
import vn.rmit.roomscanner.cp.membership.repository.MembershipRepository;

//Reads the membership a customer has right now, always from CP's own records
@Service
public class MembershipService {
    private final MembershipRepository memberships;
    private final Clock clock;

    public MembershipService(MembershipRepository memberships, Clock clock) {
        this.memberships = memberships;
        this.clock = clock;
    }

    // HTTP-09. Without a paid period that contains now, the customer is Standard.
    public MembershipView current(UUID customerId) {
        return memberships.findEffective(customerId, clock.instant())
                .map(MembershipService::premium)
                .orElseGet(() -> new MembershipView(customerId, "STANDARD", "ACTIVE", null, null, null));
    }

    private static MembershipView premium(Subscription paid) {
        return new MembershipView(paid.customerId(), "PREMIUM", "ACTIVE", paid.periodStart(), paid.periodEnd(),
                new Money(paid.amountMinor(), paid.currency()));
    }
}
