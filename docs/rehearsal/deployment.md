# #78 · Five-machine rehearsal and rollback

Run the full checklist twice, on 9 and 11 January 2027 (Vietnam time). On the second date retest all defects and repeat every flow with fresh fixtures. Both runs are pending #71 and #74. Record the actual operator of each machine before starting.

| Machine | Verify before intake |
| --- | --- |
| 1 and 2 | Each CP backend instance is healthy and registered at its reachable tailnet address. Check DB migrations, both regional shards, Redis, broker connectivity and outbox lag. |
| 3 | SPA loads the expected build. Browser requests use the gateway. Confirm callback redirects and WebSocket connectivity. |
| 4 | Confirm #71 deployed Gateway 8080 and Eureka 8761, Caddy API and PSP routes, Kafka topic ACLs and both service instances. Keep partner traffic isolated from CP-only topics. |
| 5 | Confirm the Shared PMS endpoint and Squad 1 fixtures with its operator. Verify platform discovery and ownership before booking. |

## Preflight and acceptance

1. Dinh records the release SHA, per-host image digests, last known good manifests, protected configuration revisions, migration versions, broker lag and pending financial operations. Confirm backups and backward compatibility. Obtain the #71 Compose files and project names. Verify the previous images can still be pulled.
2. Tri confirms #77 fixtures for VN/TH, Standard/Premium, admin, events, reviews and all booking groups. Long confirms #79 SPA and #74 partner access. Run register, activation, login, search and quote through the public entry point. Stop on any failed smoke check.
3. Run all seven contract acceptance checks from #77. Attach one result per check. Include successful checkout, decline then retry, last-room race, lost PP-04 reply with lookup, booking groups, cancellation and refund. Verify one winner, one confirmed reservation and consistent PSP totals where applicable.
4. Run the [escrow matrix](escrow.md), Premium lifecycle, favourite events, email and in-app notifications, review submission, archive and aggregate refresh. Check access isolation with a second account.
5. Repeat #74 PMS-T01–T13 and T16 with Squad 1. Check T15 rejection and record T14 as deferred with the publication dependency. Keep each blocked case visible.
6. Run the isolated #76 script from #144 on a test host. Capture login breaker recovery, missing instance, throttling, resend, Rating failover and reconciliation. Verify cleanup and repeat the smoke checks. Label local evidence separately from deployed behaviour.
7. Compare baseline and final health, backlog and PSP state. Record new defects with an owner, severity and retest date. Tri reviews both records.

## Rollback procedure

Stop the rollout for failed smoke checks, missing registrations, duplicate settlements, unexpected migrations or growing unresolved traffic. Dinh coordinates with the other operators. Pause new checkout and booking intake at the approved maintenance gate. Preserve inbound callbacks and reconciliation where safe. Record in-flight IDs and timestamps. Never retry an unknown payment with a fresh key.

Use the saved project name, directory, exact pinned manifest, protected environment file and explicit list of affected stateless services for each host. Review resolved image digests before replacing anything. Do not include databases, Redis, Kafka or partner services in the list.

```bash
set -eu
: "${PROJECT:?}" "${MANIFEST:?}" "${ENV_FILE:?}"
[ "$#" -gt 0 ] || exit 2
compose_previous() {
  docker compose --project-name "$PROJECT" --env-file "$ENV_FILE" -f "$MANIFEST" "$@"
}
compose_previous config --quiet
compose_previous config --images
compose_previous pull "$@"
compose_previous up -d --no-deps --wait "$@"
compose_previous ps "$@"
```

If schema or event compatibility is uncertain, stop before replacement and prepare a forward fix with the data owner. Never erase volumes, reset offsets or restore payment tables over newer PSP activity. Restore compatible backend peers as a set for transport changes such as #145. For compatible replicas, drain one host, verify discovery and health, then repeat on the other. Restore the matching gateway and SPA revisions if affected. Coordinate any PMS change with its operator.

Reconcile every captured, pending or refunded transaction by its original ID against PayPal and PP. Check outbox progress and callback delivery. Repeat the smoke suite and one controlled checkout before reopening intake. If inconsistency persists, keep the affected route paused and assign the incident.

| Date | Builds / operators | Flow / expected vs actual | Evidence / verdict | Defect / owner / retest | Rollback / reviewer |
| --- | --- | --- | --- | --- | --- |
| 9 Jan | Pending | One row per flow | Not run | — | — |
| 11 Jan | Pending | One row per flow | Not run | — | — |
