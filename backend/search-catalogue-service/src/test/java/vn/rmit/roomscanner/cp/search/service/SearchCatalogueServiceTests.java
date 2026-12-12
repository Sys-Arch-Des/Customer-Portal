package vn.rmit.roomscanner.cp.search.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.ReplyError;
import vn.rmit.roomscanner.cp.messaging.ReplyPayload;
import vn.rmit.roomscanner.cp.messaging.RetryPolicy;
import vn.rmit.roomscanner.cp.messaging.requestreply.EnvelopeSender;
import vn.rmit.roomscanner.cp.messaging.requestreply.ReplyCorrelator;
import vn.rmit.roomscanner.cp.messaging.requestreply.RequestReplyClient;
import vn.rmit.roomscanner.cp.search.controller.SearchCatalogueController;
import vn.rmit.roomscanner.cp.search.controller.SearchApiExceptionHandler;
import vn.rmit.roomscanner.cp.search.dto.ApiErrorEnvelope;
import vn.rmit.roomscanner.cp.search.dto.CatalogueResponses.ProviderPage;
import vn.rmit.roomscanner.cp.search.dto.CatalogueResponses.ProviderRooms;
import vn.rmit.roomscanner.cp.search.dto.CatalogueResponses.RoomDetail;
import vn.rmit.roomscanner.cp.search.dto.SearchCriteria;

class SearchCatalogueServiceTests {

    private static final SearchCriteria CRITERIA = new SearchCriteria("VN", "hcmc",
            LocalDate.parse("2027-01-10"), LocalDate.parse("2027-01-12"),
            "example", List.of("DOUBLE_BED"), null, List.of("FREE_WIFI"));
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void pp01UsesTheContractPayloadAndPreservesOpaqueCursorAndLimit() throws Exception {
        Harness harness = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)));
        try {
            ProviderPage page = harness.service().searchProviders(CRITERIA, "cursor/+=opaque", 50)
                    .toCompletableFuture().get(2, TimeUnit.SECONDS);

            Sent sent = harness.responder().sent().getFirst();
            JsonNode payload = harness.codec().toTree(sent.envelope().payload());
            assertThat(sent.topic()).isEqualTo("rs.pp.search.request");
            assertThat(sent.key()).isEqualTo("VN:hcmc");
            assertThat(sent.envelope().type()).isEqualTo("provider.search.request");
            assertThat(payload.path("country").asText()).isEqualTo("VN");
            assertThat(payload.path("city").asText()).isEqualTo("hcmc");
            assertNoGuestFields(payload);
            assertThat(payload.path("cursor").asText()).isEqualTo("cursor/+=opaque");
            assertThat(payload.path("limit").asInt()).isEqualTo(50);
            assertThat(payload.has("criteria")).isFalse();
            assertThat(page.items()).extracting(provider -> provider.providerId()).containsExactly("p-1");
            assertThat(page.items().getFirst().platformId()).isEqualTo("platform-14");
            assertThat(page.nextCursor()).isNull();
        } finally {
            harness.close();
        }
    }

    @Test
    void pp01DefaultsThePageSizeToTen() throws Exception {
        Harness harness = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)));
        try {
            harness.service().searchProviders(CRITERIA, null, null).toCompletableFuture().get(2, TimeUnit.SECONDS);

            JsonNode payload = harness.codec().toTree(harness.responder().sent().getFirst().envelope().payload());
            assertThat(payload.path("limit").asInt()).isEqualTo(10);
            assertThat(payload.has("cursor")).isFalse();
        } finally {
            harness.close();
        }
    }

    @Test
    void pp02NestsSearchCriteriaAndMapsProviderAndAvailableRooms() throws Exception {
        Harness harness = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)));
        try {
            ProviderRooms result = harness.service().listProviderRooms("p-1", CRITERIA).toCompletableFuture()
                    .get(2, TimeUnit.SECONDS);

            Sent sent = harness.responder().sent().getFirst();
            JsonNode payload = harness.codec().toTree(sent.envelope().payload());
            assertThat(sent.topic()).isEqualTo("rs.pp.rooms.request");
            assertThat(sent.key()).isEqualTo("p-1");
            assertThat(sent.envelope().type()).isEqualTo("room.list.request");
            assertThat(payload.path("providerId").asText()).isEqualTo("p-1");
            assertThat(payload.path("criteria").path("country").asText()).isEqualTo("VN");
            assertNoGuestFields(payload.path("criteria"));
            assertThat(payload.path("criteria").has("cursor")).isFalse();
            assertThat(payload.has("limit")).isFalse();
            assertThat(result.provider().providerId()).isEqualTo("p-1");
            assertThat(result.rooms()).extracting(room -> room.roomId()).containsExactly("r-3");
        } finally {
            harness.close();
        }
    }

    @Test
    void pp03MapsRoomAndStayDates() throws Exception {
        Harness harness = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)));
        try {
            RoomDetail result = harness.service().getRoom("r-3", CRITERIA.checkIn(), CRITERIA.checkOut())
                    .toCompletableFuture().get(2, TimeUnit.SECONDS);

            Sent sent = harness.responder().sent().getFirst();
            JsonNode payload = harness.codec().toTree(sent.envelope().payload());
            assertThat(sent.topic()).isEqualTo("rs.pp.rooms.request");
            assertThat(sent.key()).isEqualTo("r-3");
            assertThat(sent.envelope().type()).isEqualTo("room.get.request");
            assertThat(payload.path("roomId").asText()).isEqualTo("r-3");
            assertThat(payload.path("checkIn").asText()).isEqualTo("2027-01-10");
            assertThat(result.roomId()).isEqualTo("r-3");
            assertThat(result.providerId()).isEqualTo("p-1");
            assertThat(result.description()).isEqualTo("Double room with Wi-Fi.");
        } finally {
            harness.close();
        }
    }

    @Test
    void http15ThroughHttp17ReturnTheContractDataEnvelope() throws Exception {
        Harness harness = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)));
        try {
            MockMvc mvc = MockMvcBuilders.standaloneSetup(new SearchCatalogueController(harness.service()))
                    .setControllerAdvice(new SearchApiExceptionHandler()).build();

            MvcResult search = perform(mvc, org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .get("/api/v1/providers").param("country", "VN").param("city", "hcmc")
                    .param("checkIn", "2027-01-10").param("checkOut", "2027-01-12")
                    .param("cursor", "opaque-cursor").param("limit", "50"));
            assertThat(search.getResponse().getStatus()).isEqualTo(200);
            JsonNode searchBody = MAPPER.readTree(search.getResponse().getContentAsString());
            assertThat(searchBody.path("data").path("items").get(0).path("providerId").asText()).isEqualTo("p-1");
            assertThat(searchBody.has("error")).isFalse();

            MvcResult rooms = perform(mvc, providerQuery("/api/v1/providers/p-1/rooms"));
            assertThat(rooms.getResponse().getStatus()).isEqualTo(200);
            assertThat(MAPPER.readTree(rooms.getResponse().getContentAsString()).path("data").path("rooms")
                    .get(0).path("roomId").asText()).isEqualTo("r-3");
            Sent roomRequest = harness.responder().sent().get(1);
            assertThat(roomRequest.envelope().type()).isEqualTo("room.list.request");
            JsonNode roomCriteria = harness.codec().toTree(roomRequest.envelope().payload()).path("criteria");
            assertNoGuestFields(roomCriteria);

            MvcResult detail = perform(mvc, org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .get("/api/v1/rooms/r-3").param("checkIn", "2027-01-10").param("checkOut", "2027-01-12"));
            assertThat(detail.getResponse().getStatus()).isEqualTo(200);
            assertThat(MAPPER.readTree(detail.getResponse().getContentAsString()).path("data").path("description")
                    .asText()).isEqualTo("Double room with Wi-Fi.");
        } finally {
            harness.close();
        }
    }

    @Test
    void http15AndHttp16SearchWithoutGuestCounts() throws Exception {
        try (Harness harness = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)))) {
            MockMvc mvc = catalogueMvc(harness);
            assertThat(perform(mvc, providerQuery("/api/v1/providers")).getResponse().getStatus()).isEqualTo(200);
            assertThat(perform(mvc, providerQuery("/api/v1/providers/p-1/rooms")).getResponse().getStatus())
                    .isEqualTo(200);

            assertThat(harness.responder().sent()).hasSize(2);
            assertNoGuestFields(harness.codec().toTree(harness.responder().sent().get(0).envelope().payload()));
            assertNoGuestFields(harness.codec().toTree(harness.responder().sent().get(1).envelope().payload())
                    .path("criteria"));
        }
    }

    @Test
    void guestParametersFromOlderClientsAreIgnoredAndNeverForwarded() throws Exception {
        try (Harness harness = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)))) {
            MockMvc mvc = catalogueMvc(harness);
            assertThat(perform(mvc, providerQuery("/api/v1/providers").param("adults", "0").param("rooms", "9"))
                    .getResponse().getStatus()).isEqualTo(200);
            assertThat(perform(mvc, providerQuery("/api/v1/providers/p-1/rooms").param("adults", "2")
                    .param("children", "-1")).getResponse().getStatus()).isEqualTo(200);

            assertNoGuestFields(harness.codec().toTree(harness.responder().sent().get(0).envelope().payload()));
            assertNoGuestFields(harness.codec().toTree(harness.responder().sent().get(1).envelope().payload())
                    .path("criteria"));
        }
    }

    @ParameterizedTest
    @CsvSource({
        "roomTypes, QUEEN_BED",
        "categories, VILLA",
        "amenities, FREE_PARKING"
    })
    void unsupportedFiltersAreRejectedBeforeSendingKafkaRequests(String filter, String value) throws Exception {
        try (Harness harness = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)))) {
            MockMvc mvc = catalogueMvc(harness);
            assertErrorCode(perform(mvc, providerQuery("/api/v1/providers").param(filter, value)),
                    422, "VALIDATION_ERROR");
            assertErrorCode(perform(mvc, providerQuery("/api/v1/providers/p-1/rooms").param(filter, value)),
                    422, "VALIDATION_ERROR");
            assertThat(harness.responder().sent()).isEmpty();
        }
    }

    @Test
    void pp03MissingAvailabilityReturnsBadGateway() throws Exception {
        try (Harness harness = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)))) {
            harness.responder().roomDetailFixture().remove("availableQuantity");
            MvcResult response = perform(catalogueMvc(harness), roomDetailQuery());

            assertErrorCode(response, 502, "INVALID_PARTNER_RESPONSE");
        }
    }

    @Test
    void pp03ExplicitZeroAvailabilityReturnsRoomDetails() throws Exception {
        try (Harness harness = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)))) {
            harness.responder().roomDetailFixture().put("availableQuantity", 0);
            MvcResult response = perform(catalogueMvc(harness), roomDetailQuery());

            assertThat(response.getResponse().getStatus()).isEqualTo(200);
            JsonNode data = MAPPER.readTree(response.getResponse().getContentAsString()).path("data");
            assertThat(data.path("availableQuantity").asInt(-1)).isZero();
        }
    }

    @Test
    void retryablePartnerErrorBecomes503InsteadOfAnEmptySearchPage() throws Exception {
        Harness harness = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)));
        harness.responder().errorFor("PP-01");
        try {
            MockMvc mvc = MockMvcBuilders.standaloneSetup(new SearchCatalogueController(harness.service()))
                    .setControllerAdvice(new SearchApiExceptionHandler()).build();
            MvcResult response = perform(mvc, org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .get("/api/v1/providers").param("country", "VN").param("city", "hcmc")
                    .param("checkIn", "2027-01-10").param("checkOut", "2027-01-12"));

            assertThat(response.getResponse().getStatus()).isEqualTo(503);
            JsonNode body = MAPPER.readTree(response.getResponse().getContentAsString());
            assertThat(body.path("error").path("code").asText()).isEqualTo("SEARCH_TEMPORARILY_UNAVAILABLE");
            assertThat(body.path("error").path("retryable").asBoolean()).isTrue();
            assertThat(body.has("data")).isFalse();
        } finally {
            harness.close();
        }
    }

    @Test
    void missingPartnerReplyBecomes503() throws Exception {
        Harness harness = newHarness(new RetryPolicy(0, Duration.ofMillis(30)));
        harness.responder().noReplyFor("PP-01");
        try {
            SearchCatalogueController controller = new SearchCatalogueController(harness.service());
            var response = controller.searchProviders(CRITERIA, null, 10).toCompletableFuture()
                    .get(2, TimeUnit.SECONDS);

            assertThat(response.getStatusCode().value()).isEqualTo(503);
            ApiErrorEnvelope body = (ApiErrorEnvelope) response.getBody();
            assertThat(body.error().code()).isEqualTo("SEARCH_TEMPORARILY_UNAVAILABLE");
            assertThat(body.error().retryable()).isTrue();
        } finally {
            harness.close();
        }
    }

    @Test
    void providerAndRoomNotFoundRepliesMapTo404() throws Exception {
        Harness pp02 = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)));
        pp02.responder().errorFor("PP-02");
        Harness pp03 = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)));
        pp03.responder().errorFor("PP-03");
        try {
            assertThatThrownBy(() -> pp02.service().listProviderRooms("p-1", CRITERIA).toCompletableFuture()
                    .get(2, TimeUnit.SECONDS)).hasCauseInstanceOf(SearchApiException.class)
                    .satisfies(error -> assertThat(((SearchApiException) error.getCause()).status().value())
                            .isEqualTo(404));
            assertThatThrownBy(() -> pp03.service().getRoom("r-3", CRITERIA.checkIn(), CRITERIA.checkOut())
                    .toCompletableFuture().get(2, TimeUnit.SECONDS)).hasCauseInstanceOf(SearchApiException.class)
                    .satisfies(error -> assertThat(((SearchApiException) error.getCause()).status().value())
                            .isEqualTo(404));
        } finally {
            pp02.close();
            pp03.close();
        }
    }

    @Test
    void pageLimitAboveContractMaximumIsRejected() {
        Harness harness = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)));
        try {
            assertThatThrownBy(() -> harness.service().searchProviders(CRITERIA, null, 51))
                    .isInstanceOf(SearchApiException.class)
                    .satisfies(error -> assertThat(((SearchApiException) error).status().value()).isEqualTo(422));
            assertThat(harness.responder().sent()).isEmpty();
        } finally {
            harness.close();
        }
    }

    private static MockMvc catalogueMvc(Harness harness) {
        return MockMvcBuilders.standaloneSetup(new SearchCatalogueController(harness.service()))
                .setControllerAdvice(new SearchApiExceptionHandler()).build();
    }

    /** CP v0.6 §6 and PP v0.6 §3.1: search criteria carry no guest counts; guests are checked at PP-08. */
    private static void assertNoGuestFields(JsonNode criteria) {
        assertThat(criteria.has("adults")).isFalse();
        assertThat(criteria.has("children")).isFalse();
        assertThat(criteria.has("rooms")).isFalse();
    }

    private static MockHttpServletRequestBuilder providerQuery(String path) {
        return get(path).param("country", "VN").param("city", "hcmc")
                .param("checkIn", "2027-01-10").param("checkOut", "2027-01-12");
    }

    private static MockHttpServletRequestBuilder roomDetailQuery() {
        return get("/api/v1/rooms/r-3").param("checkIn", "2027-01-10").param("checkOut", "2027-01-12");
    }

    private static void assertErrorCode(MvcResult result, int status, String code) throws IOException {
        assertThat(result.getResponse().getStatus()).isEqualTo(status);
        JsonNode body = MAPPER.readTree(result.getResponse().getContentAsString());
        assertThat(body.path("error").path("code").asText()).isEqualTo(code);
        assertThat(body.has("data")).isFalse();
    }

    private static Harness newHarness(RetryPolicy policy) {
        EnvelopeCodec codec = new EnvelopeCodec();
        ReplyCorrelator correlator = new ReplyCorrelator(codec);
        FixtureResponder responder = new FixtureResponder(codec, correlator);
        RequestReplyClient client = new RequestReplyClient(responder, correlator, codec, policy);
        return new Harness(codec, responder, client, new SearchCatalogueService(client));
    }

    private static MvcResult perform(MockMvc mvc, MockHttpServletRequestBuilder request) throws Exception {
        MvcResult result = mvc.perform(request).andReturn();
        return result.getRequest().isAsyncStarted() ? mvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(result))
                .andReturn() : result;
    }

    private record Harness(EnvelopeCodec codec, FixtureResponder responder, RequestReplyClient client,
                           SearchCatalogueService service) implements AutoCloseable {
        @Override
        public void close() {
            client.close();
        }
    }

    private record Sent(String topic, String key, KafkaEnvelope<?> envelope) {
    }

    /** Test-only responder backed by the PP-01 to PP-03 Kafka entries from milestone-1/examples.json. */
    private static final class FixtureResponder implements EnvelopeSender {

        private final EnvelopeCodec codec;
        private final ReplyCorrelator correlator;
        private final JsonNode fixtures;
        private final List<Sent> sent = new ArrayList<>();
        private final Map<String, ReplyMode> modes = new HashMap<>();

        private FixtureResponder(EnvelopeCodec codec, ReplyCorrelator correlator) {
            this.codec = codec;
            this.correlator = correlator;
            try (var input = SearchCatalogueServiceTests.class.getResourceAsStream("/milestone-1/examples.json")) {
                if (input == null) {
                    throw new IllegalStateException("Missing Milestone 1 search fixtures");
                }
                fixtures = MAPPER.readTree(input).path("kafka");
            } catch (IOException exception) {
                throw new IllegalStateException("Cannot load Milestone 1 search fixtures", exception);
            }
        }

        @Override
        public CompletableFuture<Void> send(String topic, String key, KafkaEnvelope<?> envelope) {
            sent.add(new Sent(topic, key, envelope));
            Map.Entry<String, JsonNode> fixture = findFixture(envelope.type());
            if (fixture == null) {
                return CompletableFuture.failedFuture(new IllegalArgumentException(
                        "No Milestone 1 fixture for request type " + envelope.type()));
            }
            ReplyMode mode = modes.getOrDefault(fixture.getKey(), ReplyMode.SUCCESS);
            if (mode == ReplyMode.NO_REPLY) {
                return CompletableFuture.completedFuture(null);
            }
            String responseName = mode == ReplyMode.ERROR ? "error" : "success";
            JsonNode response = fixture.getValue().path(responseName);
            JsonNode fixturePayload = response.path("payload");
            Object replyPayload = fixturePayload.hasNonNull("error")
                    ? ReplyPayload.failed(codec.convert(fixturePayload.get("error"), ReplyError.class))
                    : ReplyPayload.ok(fixturePayload.get("data"));
            correlator.onReply(codec.encode(envelope.reply(response.path("type").asText(), replyPayload)));
            return CompletableFuture.completedFuture(null);
        }

        private Map.Entry<String, JsonNode> findFixture(String requestType) {
            var fields = fixtures.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                if (requestType.equals(entry.getValue().path("request").path("type").asText())) {
                    return entry;
                }
            }
            return null;
        }

        private void errorFor(String operationId) {
            modes.put(operationId, ReplyMode.ERROR);
        }

        private void noReplyFor(String operationId) {
            modes.put(operationId, ReplyMode.NO_REPLY);
        }

        private ObjectNode roomDetailFixture() {
            return (ObjectNode) fixtures.at("/PP-03/success/payload/data");
        }

        private List<Sent> sent() {
            return sent;
        }
    }

    private enum ReplyMode {
        SUCCESS,
        ERROR,
        NO_REPLY
    }
}
