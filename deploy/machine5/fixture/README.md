# Da Nang search fixture

Team 14 runs this test project in /opt/machine5-fixture. Its broker advertises **machine5:9095**. Keep the normal 9094 credentials, registry and Compose project separate. Only the tagged CP backends have access. Do not use the IP address as the Kafka hostname.

## Test from Machine 1

Extract the **9095** bundle into a new directory and run clients there. The Java client settings reference ./ca.crt. For a service use an absolute CA path in that environment. Do not reuse the 9094 CA, combine property files, or commit the credential bundle.

Use a unique group starting with platform-14. followed by a suffix. Subscribe to rs.pms.in.platform-14.response before sending to rs.pms.in.platform-14.request. Generate a new messageId and correlationId for each independent test, use the correlationId as the Kafka key, and supply the current UTC timestamp. The initial attempt is 1 and contractVersion is 1.0.

| Test | Expected |
| --- | --- |
| pms.rooms.search.request with country VN, cityCode vn-da-nang, two adults, no children, quantity 1 and a future stay | One room, fixture-pp / room-101. Three available units, two guests per unit, USD 60.00 per night. |
| pms.rooms.get.request with the same stay fields and room reference instead of the destination | The matching room, provider-1 and branch-1 on fixture-pp |
| Same search with quantity 4 | Empty items |
| Quote, booking or payment | No grant. The test inventory never creates a booking or moves money. |

## Operations on Machine 5

For a new isolated installation only, copy the reviewed source tree into an empty /opt/machine5-fixture, excluding runtime files, backups, .env and router.env. Run fixture/setup.sh with Bash as root. The script materializes a test-only copy with port 9095, independent secrets, its own network and volumes, two router replicas and a synthetic inventory responder. The Tailscale policy needs a separate TCP 9095 grant for tag:cp-backend. After verifying the expected team, tag, grants and loopback listener, enable the test forward with `tailscale serve --bg --tcp=9095 tcp://127.0.0.1:19095`. Never use Funnel.

In a root shell in /opt/machine5-fixture:

- Run `bash fixture/client.sh probe` for search, detail and out-of-stock checks.
- Run `bash fixture/client.sh publish` to renew the seven-day publication. Existing inventory expires automatically. The provider publishes only its synthetic room.
- Use `docker compose -f compose.yaml -f compose.pms.yaml -f fixture/compose.yaml ps` to inspect the test services.
- To pause testing, run `tailscale serve --tcp=9095 off` and then `docker compose -f compose.yaml -f compose.pms.yaml -f fixture/compose.yaml stop` in the test directory. Leave 9094 running.
