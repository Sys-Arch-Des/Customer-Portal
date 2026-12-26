package vn.rmit.roomscanner.cp.identity.domain;

import java.time.OffsetDateTime;
import java.util.UUID;

//An active customer whose {@code customer.activated} event was not published yet.
public record ActivatedCustomer(UUID userId, OffsetDateTime activatedAt) {
    
}
