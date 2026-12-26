package vn.rmit.roomscanner.cp.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

import vn.rmit.roomscanner.cp.identity.domain.ActivatedCustomer;
import vn.rmit.roomscanner.cp.identity.messaging.CustomerAnnouncements;
import vn.rmit.roomscanner.cp.identity.repository.AccountShardRegistry;
import vn.rmit.roomscanner.cp.identity.repository.UserAccountRepository;

//M2-35: customer.activated reaches the outbox for customers of both shards, and only once they are active. */
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false",
        "cp.identity.announcement-interval=1h"})
@AutoConfigureMockMvc
class CustomerAnnouncementTests extends LoginTestSupport {
    @Autowired
    private CustomerAnnouncements announcements;

    @Autowired
    private AccountShardRegistry shards;

    @Autowired
    private UserAccountRepository accounts;

    @Autowired
    private JdbcClient directoryDb;

    @Test
    void activeCustomersOfBothShardsAreAnnouncedAndPendingOnesAreNot() throws Exception {
        UUID vietnam = idOf(activated("VN"));
        UUID thailand = idOf(activated("TH"));
        UUID pending = idOf(registered("VN"));

        announcements.announce();

        // Another test context may announce the same account at the same time, which consumers accept.
        assertThat(events(vietnam)).isPositive();
        assertThat(events(thailand)).isPositive();
        assertThat(events(pending)).isZero();
        assertThat(shards.all()).hasSize(2).allSatisfy(shard -> assertThat(accounts.findUnannounced(shard, 1000))
                .extracting(ActivatedCustomer::userId).doesNotContain(vietnam, thailand, pending));
    }

    @Test
    void theEventNamesTheCustomerAndTheActivationTime() throws Exception {
        UUID customer = idOf(activated("VN"));

        announcements.announce();

        assertThat(directoryDb.sql("""
                SELECT message_type || ' ' || (envelope #>> '{payload,customerId}') FROM outbox_event
                WHERE message_key = :id AND envelope #>> '{payload,activatedAt}' IS NOT NULL LIMIT 1
                """).param("id", customer.toString()).query(String.class).single())
                .isEqualTo("customer.activated " + customer);
    }

    private UUID idOf(Account account) {
        return directoryDb.sql("SELECT user_id FROM account_directory WHERE email_normalized = :email")
                .param("email", account.email()).query(UUID.class).single();
    }

    private int events(UUID customer) {
        return directoryDb.sql("SELECT count(*) FROM outbox_event WHERE topic = :topic AND message_key = :id")
                .param("topic", CustomerAnnouncements.TOPIC).param("id", customer.toString())
                .query(Integer.class).single();
    }
}
