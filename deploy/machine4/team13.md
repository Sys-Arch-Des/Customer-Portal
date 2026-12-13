# Team 13 connection guide

**Before connecting**, wait for the Machine 4 operator to confirm access, topic ownership and the SCRAM cutover. This page contains no credentials.

## Join the squad network

1. Give the squad tailnet admin your exact **Tailscale login** through the agreed private channel. A GitHub handle alone is insufficient. The admin invites the verified account, adds it to `group:team13`, and runs the existing policy tests before saving.
2. Sign in to the squad tailnet and confirm `tailscale status` shows `machine4`. Use MagicDNS from the same host or container that will run the client. If it cannot resolve the name, stop and ask the operator to check the tailnet and container DNS.
3. Plan joint tests between **08:00 and 01:00 the next day, Vietnam time (UTC+7)**. GitHub schedules the daily start at 08:00. If the VM is offline, ask the operator to check the **Start Machine 4** run before retrying.

| Endpoint | Purpose | Availability |
|---|---|---|
| `machine4:9094` | Shared Kafka, via Tailscale | After operator confirmation |
| `machine4:8081`, `machine4:8762` | PP Gateway and Eureka | Reserved for Team 13 deployment |
| `machine4:8080`, `machine4:8761` | CP Gateway and Eureka | Planned in [M2-47](https://github.com/Sys-Arch-Des/Customer-Portal/issues/71) |

The public Caddy health page does not prove Kafka or Eureka access. Never use a public IP for the broker.

## Connect a PP client

Obtain only the **pp** password from the operator through the approved secret channel. Keep the following in a private client properties file outside the checkout with owner-only permissions. Replace the sample value locally.

```properties
bootstrap.servers=machine4:9094
security.protocol=SASL_PLAINTEXT
sasl.mechanism=SCRAM-SHA-512
sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required username="pp" password="<PP secret>";
group.id=rs.pp.booking
```

Tailscale encrypts the path between machines. There is no separate Kafka TLS layer in this configuration. Use a distinct `rs.pp.` consumer group per independent subscription. The operator creates topics in advance. PP can publish under `rs.pp.` and consume the specific topics listed in [provision.sh](kafka/provision.sh).

Once the operator has created the topics, check metadata without sending a business message.

```sh
kafka-topics.sh --bootstrap-server machine4:9094 --command-config "$HOME/.config/roomscanner/pp.properties" --describe --topic rs.pp.booking.outcome
```

Record the time, client role, topic and result in the joint test record. Omit credentials and connection strings. Authentication failures require checking the PP credential. Authorization failures require checking the topic, operation and consumer group with the operator.

**Contract decision required before joint testing.** [Issue #32](https://github.com/Sys-Arch-Des/Customer-Portal/issues/32) restricts writes to the sender's own prefix. The [CP contract §3](https://github.com/Sys-Arch-Des/API_CONTRACT_SQUAD7/blob/8f2b6692abe924a25748a37fa1c509dc7a9d72ef/API%20Contract%20customer%20portal.md) sends CP search requests to `rs.pp.search.request` and PP rating requests to `rs.cp.rating.request`. Both would be denied. Agree on sender-owned names or explicit topic exceptions with both teams before [the joint checkpoint](https://github.com/Sys-Arch-Des/Customer-Portal/issues/49). Never share a team identity to work around an ACL.
