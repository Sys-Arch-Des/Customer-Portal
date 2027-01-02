# Joint PMS on Machines 1 and 2

Use this override for the shared CP environment after the Payment and Booking migrations
in the [Booking rollout](../../backend/booking-service/README.md#deployment-and-routing).
Keep Team 13 on Machine 4. Leave the Machine 5 brokers on 9094 and 9095 unchanged.
Use a separate database for any fixture environment.

## Before starting the services

1. On each backend host, put the private Joint `platform-14.properties` and `ca.crt` in
   a directory outside the checkout. Restrict both files to the service operator and grant
   the containers read access. Set `PMS_JOINT_DIR` in the host's private environment file
   to that directory's absolute path. Never paste the JAAS entry, bundle or resolved
   Compose environment into an issue.
2. Use the issued `platform-14` login with `bootstrap.servers=machine5:9096`,
   `security.protocol=SASL_SSL`, `sasl.mechanism=SCRAM-SHA-512`,
   `ssl.truststore.type=PEM` and `ssl.truststore.location=ca.crt`. Keep hostname verification
   enabled. Check that **both containers** can resolve and reach the advertised hostname
   over the private network. An inbound Tailscale Serve rule alone does not supply
   outbound routing. Confirm the six topic ACLs and the `platform-14.booking` group grant
   on each machine with the operator.
3. Append `-f infra/pms/compose.joint.yml` after the normal machine overrides on every
   Compose invocation. The override supplies `JAVA_TOOL_OPTIONS` to Search and Booking.
   If a machine already sets that variable, preserve its flags and append
   `-Dcp.pms.client-file=/run/pms/platform-14.properties` in the final local override.
   The following checks the base configuration from the repository root without starting
   services. Include the machine's usual overrides when checking the deployment.

```sh
docker compose --env-file .env -f infra/docker-compose.yml -f infra/pms/compose.joint.yml --profile apps config --quiet
```

Roll out the updated images through the normal deployment process. Without the override,
the base stack needs no Joint files. Drain open PMS work before disabling a running adapter.

## Read-only smoke test

Run with Python 3.9+ and Docker access on each host. Use `docker ps` to identify the
two local containers. Ask each provider for a room granted to `platform-14` with one
available unit for two adults, a positive USD rate and confirmed dates. Run once with
`PLATFORM=platform-sq1-pp` and again with `PLATFORM=platform-sq5-pp` (Team 9).
Set the variables below to those container names, IDs and ISO dates.

```sh
python3 infra/pms/smoke.py --search "$SEARCH_CONTAINER" --booking "$BOOKING_CONTAINER" \
  --platform "$PLATFORM" --room "$ROOM_ID" --check-in "$CHECK_IN" --check-out "$CHECK_OUT"
```

The script checks read-only mounts, Joint client settings, both private health endpoints,
Booking's private `/actuator/info` and HTTP-17 through Search. A recent assignment means
the Booking consumer polled with at least one assigned partition in the last 30 seconds.
An idle replica can have no partitions. Check group membership and partition allocation
on the broker before retrying. A passing smoke check does not prove write permissions,
booking or refund processing. Keep the actuator ports private.

Record the host, image revision, provider, stay dates and sanitized output on #67.
Use the 1 January checkpoint for readiness. Run T05–T10, T14 and T16 separately in the
3 January sandbox window. T17 belongs to Squad 1 CP and Team 9 and needs its own grant
to `platform-sq1-cp`. The Machine 3 checkout test on #66 still requires the Gateway in #71.

For local regression checks, run `python3 -B -m unittest discover -s infra/pms`.
These tests mock Docker and never contact a broker.
