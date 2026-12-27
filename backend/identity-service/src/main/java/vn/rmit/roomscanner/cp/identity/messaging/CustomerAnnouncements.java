package vn.rmit.roomscanner.cp.identity.messaging;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import vn.rmit.roomscanner.cp.identity.domain.ActivatedCustomer;
import vn.rmit.roomscanner.cp.identity.repository.AccountShard;
import vn.rmit.roomscanner.cp.identity.repository.AccountShardRegistry;
import vn.rmit.roomscanner.cp.identity.repository.UserAccountRepository;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxWriter;

/* Tells Membership about every active customer with {@code customer.activated} on {@code rs.cp.identity.events}
 * (M2-35). Accounts live on the shards and the outbox in the directory, so the event is stored first and the account
 * is marked afterwards. A crash in between publishes the event again, which consumers must accept; it is never lost.
 * The same job covers password and Google accounts and the customers from before this event existed.
 */
@Component
public class CustomerAnnouncements {
    public static final String TOPIC = "rs.cp.identity.events";
    public static final String ACTIVATED = "customer.activated";
    private static final Logger log = LoggerFactory.getLogger(CustomerAnnouncements.class);
    private static final int BATCH = 100;

    public record CustomerActivated(UUID customerId, Instant activatedAt) {
    }

    private final AccountShardRegistry shards;
    private final UserAccountRepository accounts;
    private final OutboxWriter outbox;
    private final TransactionTemplate directory;

    public CustomerAnnouncements(AccountShardRegistry shards, UserAccountRepository accounts, OutboxWriter outbox,
                                 TransactionTemplate directory) {
        this.shards = shards;
        this.accounts = accounts;
        this.outbox = outbox;
        this.directory = directory;
    }

    @Scheduled(initialDelayString = "${cp.identity.announcement-interval:5s}",
            fixedDelayString = "${cp.identity.announcement-interval:5s}")
    public void announce() {
        for (AccountShard shard : shards.all()) {
            try {
                announce(shard);
            } catch (RuntimeException e) {
                // The other shard is still announced, and this one is tried again in the next run.
                log.warn("Customers of {} not announced: {}", shard.shardName(), e.getClass().getSimpleName());
            }
        }
    }

    private void announce(AccountShard shard) {
        List<ActivatedCustomer> customers = accounts.findUnannounced(shard, BATCH);
        if (customers.isEmpty()) {
            return;
        }
        directory.executeWithoutResult(status -> customers.forEach(this::enqueue));
        accounts.markAnnounced(shard, customers.stream().map(ActivatedCustomer::userId).toList());
        log.info("Announced {} customers of {}", customers.size(), shard.shardName());
    }

    private void enqueue(ActivatedCustomer customer) {
        String id = customer.userId().toString();
        outbox.enqueue(TOPIC, id, KafkaEnvelope.event(ACTIVATED, id,
                new CustomerActivated(customer.userId(), customer.activatedAt().toInstant())));
    }
}
