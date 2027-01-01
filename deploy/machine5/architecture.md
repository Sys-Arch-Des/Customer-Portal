# Machine 5 · Team 14 router

## Container view

The two router replicas run on one AWS host. Kafka partitions distribute input
between them. Both use the same PostgreSQL database. The fixture project repeats
this layout with its own broker, credentials, database and volumes.

```mermaid
flowchart LR
  CP["Customer Portal adapter"] <-->|"Tailscale · TLS + SCRAM"| K
  PP["Authorized partner portal"] <-->|"Tailscale · TLS + SCRAM"| K
  subgraph AWS["Team 14 · AWS Mumbai · Machine 5"]
    K["Kafka · 9094"]
    K <-->|"rs.pms.*"| R["Router × 2 · pms.router"]
    R <-->|"Transactions"| DB[("PostgreSQL 16 · pms")]
  end
```

Each platform has six directional topics. The broker authenticates the producer
and enforces topic ACLs. The router checks the source against the topic, checks grants,
stores a routing decision and queues its
outbound envelope before committing the input offset. A PostgreSQL advisory
lock allows one outbox publisher at a time. The [runbook](README.md) covers
the separate 9095 fixture and Squad 1 Joint deployment on 9096. No broker bridge
connects these stacks to one another or to Machine 4.

## Data model

```mermaid
erDiagram
  platform_registry ||--o{ partner_grant : origin
  platform_registry ||--o{ partner_grant : source
  platform_registry ||--o{ catalog_listing : source
  platform_registry ||--o{ order_route : origin
  platform_registry ||--o{ order_route : source
  platform_registry ||--o{ hop_correlation : origin
  platform_registry ||--o{ hop_correlation : destination
  platform_registry ||--o{ dedup_record : actor
  platform_registry ||--o{ router_pending : origin
  router_pending {
    text origin PK,FK
    text correlation PK
    smallint attempt PK
    jsonb context
    timestamptz deadline
  }
  router_outbox {
    bigint seq PK
    text topic
    text message_key
    jsonb envelope
  }
  router_quarantine {
    bigint seq PK
    text topic
    text message_key
    jsonb envelope
    text reason
    timestamptz failed_at
  }
```

The router matches a pending request to its hops by origin, inbound correlation
and attempt. Hop history survives the pending row. Outbox and quarantine rows
have independent lifetimes. A quarantined row retains the original sequence
number after the outbox row is deleted. The application can insert quarantine
rows but cannot read or edit them.

See the [base schema](postgres/01-schema.sql) and [additive router tables](router/001-router.sql).
The change introduces no CP HTTP endpoint. The optional nullable `leadGuestName`
on `pms.booking.create` is forwarded to the source PP and excluded from logs.
