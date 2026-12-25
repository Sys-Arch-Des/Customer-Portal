package vn.rmit.roomscanner.cp.membership;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.membership.domain.MembershipPlan;
import vn.rmit.roomscanner.cp.membership.repository.MembershipRepository;

//HTTP-09 through the controller, the error envelope and the real database. */
@AutoConfigureMockMvc
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
class MembershipApiTests extends MembershipTestDatabase {
    private static final String ME = "/api/v1/memberships/me";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private MembershipRepository memberships;

    @Test
    void aCustomerWithoutAPurchaseIsStandard() throws Exception {
        UUID customer = UUID.randomUUID();

        JsonNode data = data(me(customer.toString(), "CUSTOMER"));

        assertThat(data.get("customerId").asText()).isEqualTo(customer.toString());
        assertStandard(data);
    }

    @Test
    void anUnpaidPurchaseIsStillStandard() throws Exception {
        UUID customer = UUID.randomUUID();
        buy(customer);

        assertStandard(data(me(customer.toString(), "CUSTOMER")));
    }

    @Test
    void aPaidCustomerSeesThePremiumPeriodAndAmount() throws Exception {
        UUID customer = UUID.randomUUID();
        Instant start = Instant.now().truncatedTo(ChronoUnit.SECONDS).minus(Duration.ofDays(1));
        Instant end = plan().periodEnd(start);
        memberships.activate(buy(customer), UUID.randomUUID(), start, end);

        JsonNode data = data(me(customer.toString(), "CUSTOMER"));

        assertThat(data.get("membership").asText()).isEqualTo("PREMIUM");
        assertThat(data.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(data.get("startsAt").asText()).isEqualTo(start.toString());
        assertThat(data.get("premiumUntil").asText()).isEqualTo(end.toString());
        assertThat(data.at("/amountPaid/amount").asLong()).isEqualTo(10_000);
        assertThat(data.at("/amountPaid/currency").asText()).isEqualTo("USD");
    }

    @Test
    void premiumEndsWithThePeriodEvenBeforeTheExpiryJobRuns() throws Exception {
        UUID customer = UUID.randomUUID();
        Instant end = Instant.now().minusSeconds(1);
        memberships.activate(buy(customer), UUID.randomUUID(), end.minus(Duration.ofDays(365)), end);

        assertStandard(data(me(customer.toString(), "CUSTOMER")));
    }

    @Test
    void oneCustomersPremiumIsNotAnothers() throws Exception {
        Instant start = Instant.now().minusSeconds(60);
        memberships.activate(buy(UUID.randomUUID()), UUID.randomUUID(), start, plan().periodEnd(start));

        assertStandard(data(me(UUID.randomUUID().toString(), "CUSTOMER")));
    }

    @Test
    void refusesAMissingIdentityAndOtherRoles() throws Exception {
        MockHttpServletResponse guest = mvc.perform(get(ME)).andReturn().getResponse();

        assertThat(guest.getStatus()).isEqualTo(401);
        assertThat(json.readTree(guest.getContentAsString()).at("/error/code").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(me("not-a-uuid", "CUSTOMER").getStatus()).isEqualTo(401);
        assertThat(me(UUID.randomUUID().toString(), "ADMIN").getStatus()).isEqualTo(403);
    }

    private static void assertStandard(JsonNode data) {
        assertThat(data.get("membership").asText()).isEqualTo("STANDARD");
        assertThat(data.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(data.get("premiumUntil").isNull()).isTrue();
        assertThat(data.get("amountPaid").isNull()).isTrue();
    }

    private MockHttpServletResponse me(String customerId, String role) throws Exception {
        return mvc.perform(get(ME).header("X-User-Id", customerId).header("X-User-Role", role))
                .andReturn().getResponse();
    }

    private JsonNode data(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(200);
        return json.readTree(response.getContentAsString()).get("data");
    }

    private UUID buy(UUID customer) {
        UUID purchase = UUID.randomUUID();
        assertThat(memberships.insertPending(purchase, customer, plan())).isTrue();
        return purchase;
    }

    private MembershipPlan plan() {
        return memberships.findPlanOnSale(MembershipPlan.PREMIUM_ANNUAL).orElseThrow();
    }
}
