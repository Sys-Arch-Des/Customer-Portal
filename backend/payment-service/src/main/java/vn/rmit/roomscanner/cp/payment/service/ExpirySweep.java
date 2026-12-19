package vn.rmit.roomscanner.cp.payment.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Marks unapproved attempts {@code EXPIRED} once their {@code payBy} has passed. */
@Component
public class ExpirySweep {

    private static final Logger log = LoggerFactory.getLogger(ExpirySweep.class);
    private final SettlementService settlement;

    public ExpirySweep(SettlementService settlement) {
        this.settlement = settlement;
    }

    @Scheduled(fixedDelayString = "${cp.payment.expiry-sweep:30s}", initialDelayString = "${cp.payment.expiry-sweep:30s}")
    void run() {
        try {
            settlement.expireUnapproved();
        } catch (RuntimeException failure) {
            log.warn("Payment expiry sweep failed: {}", failure.getMessage());
        }
    }
}
