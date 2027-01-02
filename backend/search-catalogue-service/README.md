# Search and Catalogue

## Machine 5 partner discovery

For Joint on port 9096, use the [two-service deployment and smoke check](../../infra/pms/README.md).
The standalone example below is for fixture discovery on port 9095.

The ordinary PP-01, PP-02 and PP-03 client uses Spring Kafka on Machine 4.
To also search PMS, set the Java option `--cp.pms.client-file=/absolute/path/platform-14.properties`
on Search. For Joint checkout, [configure Booking on the same Joint broker](../booking-service/README.md#shared-pms-bookings-m2-43). Mount the client file and its CA read-only. A relative truststore path resolves
beside the client file. Keep both outside Git. Use the dedicated fixture bundle with
`machine5:9095`, SASL_SSL, SCRAM-SHA-512 and hostname verification. No client file means PP only.
Use the advertised broker hostname, including when testing via a private tunnel.

For a container on a host with private Machine 5 access, add a local Compose override like the
following. Replace the example path with a directory containing only the client bundle. Keep the
override outside Git and omit it to run the ordinary PP-only stack.

```yaml
services:
  search-catalogue-service:
    volumes:
      - /absolute/path/to/client-bundle:/run/pms:ro
    environment:
      JAVA_TOOL_OPTIONS: "-Dcp.pms.client-file=/run/pms/platform-14.properties"
```

The PMS client reads all response partitions on each replica starting at the end before sending.
Search and details use the PMS §4.4 reply window of five seconds per attempt. A missing reply,
retryable send failure or retryable PMS error allows at most two resends. Each resend keeps the
Kafka key, correlation ID and payload, increments the attempt and generates a fresh message ID.
The first success or non-retryable error from any issued attempt wins after the key, correlation ID,
operation, contract version and PMS source match. The total deadline is 15 seconds including queue
and reconnect time. The client's connection loop runs separately from PP.
Search failures preserve PP results. Opening a partner room never falls back to a local room with the same ID.

| Field | Meaning |
| --- | --- |
| Identity country of residence | VN uses shard 1 and US uses shard 2. This field never selects a PMS route. |
| PMS country and cityCode | The property's destination. Đà Nẵng maps to VN / vn-da-nang and Bangkok to TH / th-bangkok. Other destinations still go to PP-01. |
| Partner room | The pair of room.platformId and room.entityId. Squad 7 sources are excluded from PMS. |

HTTP-15 and HTTP-17 extensions are documented in the [SPA catalogue](../../frontend/src/modules/search/README.md).
The optional test `SearchCatalogueServiceTests.machine5FixtureSearchAndDetailsAlongsidePp01`
uses a local PP-01 responder and the real fixture broker. Set `PMS_FIXTURE_CLIENT` to the private
9095 properties path and `PMS_FIXTURE_CHECK_IN` to a future date with an active fixture.
Run the following in `backend` with Java 21.

```sh
mvn -pl search-catalogue-service -am test -Dtest=SearchCatalogueServiceTests -Dsurefire.failIfNoSpecifiedTests=false
```

The test reads search and details for two adults and one room for two nights.
It makes no quote, reservation or payment.
