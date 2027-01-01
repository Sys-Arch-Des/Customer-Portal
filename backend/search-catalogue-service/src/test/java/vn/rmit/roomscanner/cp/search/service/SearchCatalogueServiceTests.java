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
            LocalDate.parse("2027-01-10"), LocalDate.parse("2027-01-12"), 2, null, null,
            "example", List.of("DOUBLE_BED"), null, List.of("FREE_WIFI"));
    private static final ObjectMapper MAPPER = new ObjectMapper();
    // 5 Jan 2027, midnight in Los Angeles, so the 10–12 Jan stays below stay in the future
    private static final java.time.Clock TODAY_5_JAN = java.time.Clock.fixed(
            java.time.Instant.parse("2027-01-05T08:00:00Z"), java.time.ZoneOffset.UTC);

    @Test
    void checkInCutoffTracksLosAngelesMidnightInWinterAndSummer() {
        for (String midnight : new String[]{"2027-01-10T08:00:00Z", "2027-07-10T07:00:00Z"}) {
            var clock = java.time.Clock.fixed(java.time.Instant.parse(midnight).minusSeconds(1), java.time.ZoneOffset.UTC);
            assertThat(LocalDate.now(clock.withZone(SearchCriteria.PROPERTY_ZONE)).getDayOfMonth()).isEqualTo(9);
            clock = java.time.Clock.offset(clock, java.time.Duration.ofSeconds(1));
            assertThat(LocalDate.now(clock.withZone(SearchCriteria.PROPERTY_ZONE)).getDayOfMonth()).isEqualTo(10);
        }
    }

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
            assertThat(payload.path("children").asInt()).isZero();
            assertThat(payload.path("rooms").asInt()).isEqualTo(1);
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
    void pp01DefaultsThePageSizeToTenAndOmittedGuestFiltersToContractDefaults() throws Exception {
        Harness harness = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)));
        try {
            harness.service().searchProviders(CRITERIA, null, null).toCompletableFuture().get(2, TimeUnit.SECONDS);

            JsonNode payload = harness.codec().toTree(harness.responder().sent().getFirst().envelope().payload());
            assertThat(payload.path("limit").asInt()).isEqualTo(10);
            assertThat(payload.path("children").asInt()).isZero();
            assertThat(payload.path("rooms").asInt()).isEqualTo(1);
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
            MockMvc mvc = MockMvcBuilders.standaloneSetup(new SearchCatalogueController(harness.service(), TODAY_5_JAN))
                    .setControllerAdvice(new SearchApiExceptionHandler()).build();

            MvcResult search = perform(mvc, org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .get("/api/v1/providers").param("country", "VN").param("city", "hcmc")
                    .param("checkIn", "2027-01-10").param("checkOut", "2027-01-12").param("adults", "2")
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
            assertThat(roomCriteria.path("adults").asInt()).isEqualTo(1);
            assertThat(roomCriteria.path("children").asInt(-1)).isZero();
            assertThat(roomCriteria.path("rooms").asInt()).isEqualTo(1);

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
    void http15StillRequiresAdults() throws Exception {
        try (Harness harness = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)))) {
            MvcResult response = perform(catalogueMvc(harness), providerQuery("/api/v1/providers"));

            assertErrorCode(response, 422, "VALIDATION_ERROR");
            assertThat(harness.responder().sent()).isEmpty();
        }
    }

    @Test
    void http16RejectsGuestCountsOutsideTheAllowedRange() throws Exception {
        try (Harness harness = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)))) {
            MockMvc mvc = catalogueMvc(harness);
            assertErrorCode(perform(mvc, providerQuery("/api/v1/providers/p-1/rooms").param("adults", "0")),
                    422, "VALIDATION_ERROR");
            assertErrorCode(perform(mvc, providerQuery("/api/v1/providers/p-1/rooms").param("rooms", "2")),
                    422, "VALIDATION_ERROR");
            assertThat(harness.responder().sent()).isEmpty();
        }
    }

    @Test
    void pastCheckInIsRejectedOnHttp15To17BeforeSendingKafkaRequests() throws Exception {
        try (Harness harness = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)))) {
            MockMvc mvc = catalogueMvc(harness);
            assertErrorCode(perform(mvc, get("/api/v1/providers").param("country", "VN").param("city", "hcmc")
                    .param("checkIn", "2027-01-04").param("checkOut", "2027-01-06").param("adults", "2")),
                    422, "VALIDATION_ERROR");
            assertErrorCode(perform(mvc, get("/api/v1/providers/p-1/rooms").param("country", "VN").param("city", "hcmc")
                    .param("checkIn", "2027-01-04").param("checkOut", "2027-01-06")), 422, "VALIDATION_ERROR");
            assertErrorCode(perform(mvc, get("/api/v1/rooms/r-3").param("checkIn", "2027-01-04")
                    .param("checkOut", "2027-01-06")), 422, "VALIDATION_ERROR");
            assertThat(harness.responder().sent()).isEmpty();
        }
    }

    @Test
    void stayOver30NightsIsRejectedOnHttp15To17AndThirtyNightsIsAllowed() throws Exception {
        try (Harness harness = newHarness(new RetryPolicy(0, Duration.ofSeconds(1)))) {
            MockMvc mvc = catalogueMvc(harness);
            assertErrorCode(perform(mvc, get("/api/v1/providers").param("country", "VN").param("city", "hcmc")
                    .param("checkIn", "2027-01-10").param("checkOut", "2027-02-10").param("adults", "2")),
                    422, "VALIDATION_ERROR");
            assertErrorCode(perform(mvc, get("/api/v1/providers/p-1/rooms").param("country", "VN").param("city", "hcmc")
                    .param("checkIn", "2027-01-10").param("checkOut", "2027-02-10")), 422, "VALIDATION_ERROR");
            assertErrorCode(perform(mvc, get("/api/v1/rooms/r-3").param("checkIn", "2027-01-10")
                    .param("checkOut", "2027-02-10")), 422, "VALIDATION_ERROR");
            assertThat(harness.responder().sent()).isEmpty();
        }
        assertThat(new SearchCriteria("VN", "hcmc", LocalDate.parse("2027-01-10"), LocalDate.parse("2027-02-09"),
                2, null, null, null, null, null, null).isStayLengthValid()).isTrue();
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
            assertErrorCode(perform(mvc, providerQuery("/api/v1/providers").param("adults", "2").param(filter, value)),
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
            MockMvc mvc = MockMvcBuilders.standaloneSetup(new SearchCatalogueController(harness.service(), TODAY_5_JAN))
                    .setControllerAdvice(new SearchApiExceptionHandler()).build();
            MvcResult response = perform(mvc, org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .get("/api/v1/providers").param("country", "VN").param("city", "hcmc")
                    .param("checkIn", "2027-01-10").param("checkOut", "2027-01-12").param("adults", "2"));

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
            SearchCatalogueController controller = new SearchCatalogueController(harness.service(), TODAY_5_JAN);
            var response = controller.searchProviders(CRITERIA, null, null, 10).toCompletableFuture()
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
        return MockMvcBuilders.standaloneSetup(new SearchCatalogueController(harness.service(), TODAY_5_JAN))
                .setControllerAdvice(new SearchApiExceptionHandler()).build();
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
        return newHarness(policy, new PmsCatalogue(java.util.Optional.empty(), MAPPER));
    }

    private static Harness newHarness(RetryPolicy policy, PmsCatalogue pms) {
        EnvelopeCodec codec = new EnvelopeCodec();
        ReplyCorrelator correlator = new ReplyCorrelator(codec);
        FixtureResponder responder = new FixtureResponder(codec, correlator);
        RequestReplyClient client = new RequestReplyClient(responder, correlator, codec, policy);
        return new Harness(codec, responder, client, new SearchCatalogueService(client, pms));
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

    private static final SearchCriteria DA_NANG = new SearchCriteria("VN", "Đà Nẵng",
            CRITERIA.checkIn(), CRITERIA.checkOut(), 2, 0, 1, null, null, null, null);

    @Test
    void routesByDestinationAndKeepsLocalResultsOnPmsTimeout() throws Exception {
        assertThat(PmsCatalogue.cityCode("VN", "da-nang")).isEqualTo("vn-da-nang");
        assertThat(PmsCatalogue.cityCode("TH", "Bangkok")).isEqualTo("th-bangkok");
        assertThat(PmsCatalogue.cityCode("US", "Bangkok")).isNull();
        assertThat(PmsCatalogue.cityCode("US", "new-york")).isNull();
        var pms = new PmsCatalogue(java.util.Optional.of((op, payload) -> {
            assertThat(op).isEqualTo("pms.rooms.search");
            assertThat(payload).containsEntry("cityCode", "vn-da-nang").containsEntry("quantity", 1)
                    .doesNotContainKeys("city", "countryOfResidence", "customerId", "shardId");
            return CompletableFuture.failedFuture(new java.util.concurrent.TimeoutException());
        }), MAPPER);
        try (var harness = newHarness(RetryPolicy.DEFAULT, pms)) {
            var page = harness.service().search(DA_NANG, null, null, 10).toCompletableFuture().get();
            assertThat(page.partnersUnavailable()).isTrue();
            assertThat(page.items()).hasSize(1);
            assertThat(page.partnerRooms()).isEmpty();
            assertThat(harness.responder().sent().getFirst().topic()).isEqualTo("rs.pp.search.request");
        }
    }

    @Test
    void partnerPagesUseScopedKeysAndCannotLeakLocalRoomsOrRestartPp() throws Exception {
        var data = MAPPER.createObjectNode();
        var items = data.putArray("items");
        for (String source : List.of("platform-13", "platform-14", " PLATFORM-13 ", "partner-a", "partner-a", "partner-b")) {
            var item = items.addObject().put("roomName", "Double").put("providerName", "Hotel")
                    .put("country", "VN").put("cityCode", "vn-da-nang").put("roomType", "DOUBLE_BED")
                    .put("capacity", 2).put("availableQuantity", 3);
            for (var key : List.of("room", "provider", "branch")) {
                item.putObject(key).put("platformId", source).put("entityId", key + "-1");
            }
        }
        data.putArray("unavailableSourcePlatformIds").add("partner-c");
        data.put("nextCursor", "pms-next");
        var pms = new PmsCatalogue(java.util.Optional.of((op, payload) -> {
            assertThat(payload).containsEntry("cursor", "pms-current");
            return CompletableFuture.completedFuture(MAPPER.createObjectNode().set("data", data));
        }), MAPPER);
        try (var harness = newHarness(RetryPolicy.DEFAULT, pms)) {
            var page = harness.service().search(DA_NANG, null, "pms-current", 10).toCompletableFuture().get();
            assertThat(page.partnersUnavailable()).isTrue();
            assertThat(page.partnerNextCursor()).isEqualTo("pms-next");
            assertThat(page.partnerRooms()).extracting(item -> item.room().platformId())
                    .containsExactly("partner-a", "partner-b");
            assertThat(harness.responder().sent()).isEmpty();
        }
    }

    @Test
    void bangkokSearchCombinesBothSourcesAndOpensTheScopedRoom() throws Exception {
        var listing = MAPPER.readTree("""
                {"room":{"platformId":"platform-sq1-pp","entityId":"r-3"},
                 "branch":{"platformId":"platform-sq1-pp","entityId":"b-1"},
                 "provider":{"platformId":"platform-sq1-pp","entityId":"p-1"},
                 "country":"TH","cityCode":"th-bangkok","cityName":"Bangkok",
                 "roomName":"Garden","providerName":"Riverside","roomType":"DOUBLE_BED",
                 "capacity":2,"availableQuantity":2,"propertyTimeZone":"Asia/Bangkok",
                 "priceHintPerNight":{"amount":6000,"currency":"USD"},
                 "bookingRules":{"maxNights":30},"address":{"line":"River Road"},
                 "allowedOriginPlatformIds":["platform-14"]}
                """);
        var pms = new PmsCatalogue(java.util.Optional.of((op, payload) -> {
            assertThat(payload).containsEntry("adults", 2).containsEntry("quantity", 1);
            var reply = MAPPER.createObjectNode();
            if ("pms.rooms.search".equals(op)) {
                assertThat(payload).containsEntry("country", "TH").containsEntry("cityCode", "th-bangkok");
                reply.putObject("data").putArray("items").add(listing);
            } else {
                assertThat(op).isEqualTo("pms.rooms.get");
                JsonNode requestedRoom = MAPPER.valueToTree(payload.get("room"));
                assertThat(requestedRoom).isEqualTo(listing.path("room"));
                reply.set("data", listing);
            }
            return CompletableFuture.completedFuture(reply);
        }), MAPPER);
        try (var harness = newHarness(RetryPolicy.DEFAULT, pms)) {
            var mvc = catalogueMvc(harness);
            var page = perform(mvc, get("/api/v1/providers").param("city", "BKK").param("country", "TH")
                    .param("checkIn", "2027-01-10").param("checkOut", "2027-01-12").param("adults", "2"));
            var data = MAPPER.readTree(page.getResponse().getContentAsByteArray()).path("data");
            assertThat(data.path("items").size()).isOne();
            assertThat(data.at("/partnerRooms/0/room")).isEqualTo(listing.path("room"));
            assertThat(data.at("/partnerRooms/0").has("allowedOriginPlatformIds")).isFalse();
            var response = perform(mvc, roomDetailQuery().param("platformId", "platform-sq1-pp"));
            var detail = MAPPER.readTree(response.getResponse().getContentAsByteArray()).path("data");
            assertThat(detail.at("/bookingRules/maxNights").asInt()).isEqualTo(30);
            assertThat(detail.at("/address/line").asText()).isEqualTo("River Road");
            assertThat(detail.has("allowedOriginPlatformIds")).isFalse();
            assertThat(harness.responder().sent()).hasSize(1);
        }
    }

    @Test
    void partnerDetailRejectsWrongSourceAndDoesNotFallBackToPp03() throws Exception {
        var pms = new PmsCatalogue(java.util.Optional.of((op, payload) -> {
            assertThat(op).isEqualTo("pms.rooms.get");
            var item = MAPPER.createObjectNode().put("roomName", "Double").put("providerName", "Hotel")
                    .put("roomType", "DOUBLE_BED").put("capacity", 2).put("availableQuantity", 3);
            for (var key : List.of("room", "provider", "branch")) {
                item.putObject(key).put("platformId", "partner-b").put("entityId", key + "-1");
            }
            return CompletableFuture.completedFuture(MAPPER.createObjectNode().set("data", item));
        }), MAPPER);
        try (var harness = newHarness(RetryPolicy.DEFAULT, pms)) {
            MvcResult response = perform(catalogueMvc(harness),
                    org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/rooms/room-1")
                        .param("platformId", "partner-a").param("checkIn", "2027-01-10").param("checkOut", "2027-01-11"));
            assertThat(response.getResponse().getStatus()).isEqualTo(503);
            assertThat(harness.responder().sent()).isEmpty();
        }
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "PMS_FIXTURE_CLIENT", matches = ".+")
    void machine5FixtureSearchAndDetailsAlongsidePp01() throws Exception {
        var kafka = new vn.rmit.roomscanner.cp.search.messaging.KafkaPmsClient(
                java.nio.file.Path.of(System.getenv("PMS_FIXTURE_CLIENT")), MAPPER);
        var pms = new PmsCatalogue(java.util.Optional.of(kafka), MAPPER);
        kafka.start();
        try (var harness = newHarness(RetryPolicy.DEFAULT, pms)) {
            assertThat(kafka.awaitAssignment(Duration.ofSeconds(30))).isTrue();
            var mvc = catalogueMvc(harness);
            String date = System.getenv().getOrDefault("PMS_FIXTURE_CHECK_IN", "2027-01-06");
            String end = LocalDate.parse(date).plusDays(2).toString();
            var search = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/providers")
                    .param("country", "VN").param("city", "Đà Nẵng").param("adults", "2")
                    .param("checkIn", date).param("checkOut", end);
            var page = MAPPER.readTree(perform(mvc, search).getResponse().getContentAsByteArray()).path("data");
            assertThat(page.path("items").size()).isEqualTo(1);
            assertThat(page.path("partnersUnavailable").asBoolean()).isFalse();
            assertThat(page.at("/partnerRooms/0/room/platformId").asText()).isEqualTo("fixture-pp");
            assertThat(page.at("/partnerRooms/0/room/entityId").asText()).isEqualTo("room-101");
            var get = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/rooms/room-101")
                    .param("platformId", "fixture-pp").param("adults", "2")
                    .param("checkIn", date).param("checkOut", end);
            var detail = MAPPER.readTree(perform(mvc, get).getResponse().getContentAsByteArray()).path("data");
            assertThat(detail.path("room")).isEqualTo(page.at("/partnerRooms/0/room"));
            assertThat(detail.path("capacity").asInt()).isEqualTo(2);
            assertThat(detail.path("availableQuantity").asInt()).isEqualTo(3);
            assertThat(detail.at("/priceHintPerNight/amount").asInt()).isEqualTo(6000);
            assertThat(detail.at("/priceHintPerNight/currency").asText()).isEqualTo("USD");
            assertThat(harness.responder().sent()).hasSize(1);
        } finally {
            kafka.close();
        }
    }

    private enum ReplyMode {
        SUCCESS,
        ERROR,
        NO_REPLY
    }
}
