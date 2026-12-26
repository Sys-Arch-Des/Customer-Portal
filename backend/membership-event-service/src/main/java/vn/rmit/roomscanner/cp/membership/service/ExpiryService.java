package vn.rmit.roomscanner.cp.membership.service;

import java.time.Clock;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import vn.rmit.roomscanner.cp.membership.domain.Subscription;
import vn.rmit.roomscanner.cp.membership.messaging.MembershipEvents;
import vn.rmit.roomscanner.cp.membership.repository.MembershipRepository;

/* Ends paid years (CP-SUB-S02). Premium already stops at {@code period_end} for every read; this job records the
 * change and announces it once, so Notification can send the expiry email.
 */
@Service
public class ExpiryService {
    private static final Logger log = LoggerFactory.getLogger(ExpiryService.class);
    private static final int BATCH = 100;

    private final MembershipRepository memberships;
    private final MembershipEvents events;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public ExpiryService(MembershipRepository memberships, MembershipEvents events, TransactionTemplate transaction,
                         Clock clock) {
        this.memberships = memberships;
        this.events = events;
        this.transaction = transaction;
        this.clock = clock;
    }

    @Scheduled(initialDelayString = "${cp.membership.expiry-sweep:1m}",
            fixedDelayString = "${cp.membership.expiry-sweep:1m}")
    public void sweep() {
        Instant now = clock.instant();
        transaction.executeWithoutResult(status ->
                memberships.lockEnded(now, BATCH).forEach(ended -> expire(ended, now)));
    }

    //Runs inside the caller's transaction. Does nothing if the year has not ended or was expired before. */
    void expire(Subscription ended, Instant now) {
        if (memberships.expire(ended.subscriptionId(), now)) {
            events.expired(ended, now);
            log.info("Membership {} expired", ended.subscriptionId());
        }
    }
}
