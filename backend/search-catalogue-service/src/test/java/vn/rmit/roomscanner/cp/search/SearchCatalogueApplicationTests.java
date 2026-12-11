package vn.rmit.roomscanner.cp.search;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import vn.rmit.roomscanner.cp.messaging.RetryPolicy;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxWriter;
import vn.rmit.roomscanner.cp.messaging.requestreply.RequestReplyClient;

/**
 * Search & Catalogue owns no database. It still gets the request/reply client from cp-messaging (PP-01 to PP-03),
 * but no outbox or inbox, and starting it must not require a DataSource (M2-06).
 */
@SpringBootTest(properties = "eureka.client.enabled=false")
class SearchCatalogueApplicationTests {

    @Autowired
    private ApplicationContext context;

    @Test
    void startsWithTheRequestReplyClientAndWithoutAnOutbox() {
        assertThat(context.getBean(RequestReplyClient.class).policy()).isEqualTo(RetryPolicy.DEFAULT);
        assertThat(context.getBeansOfType(OutboxWriter.class)).isEmpty();
    }
}
