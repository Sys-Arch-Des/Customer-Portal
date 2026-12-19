# RoomScanner · Customer Portal (Team 14, Squad 7)

Customer Portal subsystem of RoomScanner. Ultimo backend (Spring Boot microservices), Ultimo frontend
(React headless components) and Ultimo integration with the Provider Portal (Team 13) over Kafka.

## Team

| Full name | Student ID | GitHub | Role |
|---|---|---|---|
| Nguyen Truong Dinh | S4137475 | [jasonD1101](https://github.com/jasonD1101) | Scrum Master, Backend Lead |
| Le Minh Long | S3857509 | [nobi098](https://github.com/nobi098) | Product Owner, Frontend Lead |
| Le Nguyen Minh Tri | S3929259 | [Dua4Fun](https://github.com/Dua4Fun) | Documentation Lead |

API contract: [Sys-Arch-Des/API_CONTRACT_SQUAD7](https://github.com/Sys-Arch-Des/API_CONTRACT_SQUAD7) ·
Board: [Customer Portal - Team 14](https://github.com/orgs/Sys-Arch-Des/projects/7)

[Customer Portal data model](docs/data-model/README.md) · [Editable Squad 7 ERD](docs/data-model/RoomScanner-Squad7-M2.drawio)

## Repository layout

```
backend/            Maven multi-module (Spring Boot 3.5.16, Spring Cloud 2025.0.3, Java 21)
  cp-messaging/       shared Kafka library: envelope, request/reply with retries, outbox, inbox (contract §1.3, D1)
  discovery-server/   Netflix Eureka with basic auth (BE-U06)
  api-gateway/        Spring Cloud Gateway: routes, rate limit, login circuit breaker, 503 fallback
  *-service/          seven CP microservices, each with controller / service / repository layers
frontend/           React + TypeScript + Vite SPA (pages, modules, headless, shared; see frontend/ARCHITECTURE.md)
infra/              local Docker Compose: Postgres cluster + 4 shards, 4 Redis, Kafka, Eureka, Gateway; smoke test
deploy/machine4/    shared Machine 4 on Azure: Kafka, Caddy, rate-limit Redis, night stop
.github/            CI, the pull-request template with the Definition of Done, and templates/
                    (branch, commit, PR and P0–P3 review guides)
```

## Ports

| Component | Port | Database |
|---|---|---|
| api-gateway | 8080 | — |
| discovery-server | 8761 | — |
| identity-service | 8001 | identity_directory |
| search-catalogue-service | 8002 | — |
| rating-service | 8003 | review_directory |
| membership-event-service | 8004 | membership_db |
| booking-service | 8005 | booking_db |
| payment-service | 8006 | payment_db |
| notification-service | 8007 | notification_db |
| Postgres shared cluster | 5432 | six service databases |
| Identity shards VN / TH | 5433 / 5434 | identity_shard_vn / identity_shard_th |
| Review shards 1 / 2 | 5435 / 5436 | review_shard_1 / review_shard_2 |
| Redis: revocation / rate-limit / routing / rating-cache | 6379 / 6380 / 6381 / 6382 | — |
| Kafka | 9094 | — |
| Frontend (dev) | 5173 | — |

## Run locally

Requirements: JDK 21, Maven 3.9+, Node 22+, Docker.

```sh
cp .env.example .env                                                        # set every password
docker compose -f infra/docker-compose.yml --env-file .env up -d --build --wait   # one command: platform
infra/smoke-test.sh                                                         # checks the running stack
```

The platform command starts the shared Postgres cluster (six databases), two account shards, two review
shards, the four Redis roles, Kafka in KRaft mode, Eureka and the Gateway. Add `--profile apps` to also run
the seven services and the SPA in containers; the smoke test then also checks Eureka registration on ports
8001–8007 and the Flyway baseline in each database.

To run one service on the host instead (for debugging), keep the platform running and give the service the same
passwords and host ports as the containers. Its built-in defaults (`change-me`, port 5432) are for tests only.

```sh
set -a; . ./.env; set +a                                   # passwords and any *_HOST_PORT overrides
export BOOKING_DB_PORT=${POSTGRES_SHARED_HOST_PORT:-5432} EUREKA_PORT=${EUREKA_HOST_PORT:-8761} \
       KAFKA_BOOTSTRAP=localhost:${KAFKA_HOST_PORT:-9094}
cd backend && mvn -q -DskipTests package && java -jar booking-service/target/booking-service-*.jar
```

Use the matching `<SERVICE>_DB_PORT` for other services; Identity and Rating also take `*_REDIS_PORT`. Their shard
DSNs default to `localhost:5433`–`5436`; if you moved a shard's host port, export its DSN too, for example
`IDENTITY_SHARD_1_DSN=jdbc:postgresql://localhost:${IDENTITY_SHARD_VN_HOST_PORT:-5433}/identity_shard_vn`.

- Each service connects with its own role (`booking_service` → `booking_db` only). The roles and databases are
  created by `infra/postgres/init-*.sh` from the passwords in `.env`, **only on an empty volume**. After you
  change a password, recreate the volumes: `docker compose -f infra/docker-compose.yml --env-file .env down -v`.
- If a port is taken on your laptop (for example 5432 by a native Postgres), set its `*_HOST_PORT` in `.env`.
  Ports inside the Compose network stay on the squad plan. Host ports bind to `127.0.0.1` only.
- Passwords in `.env` use letters, digits, `_` and `-` only (`openssl rand -hex 24`); the smoke test checks this.
- Eureka refuses registration and registry reads without `EUREKA_USER` / `EUREKA_PASSWORD`
  (`curl -u eureka:<password> http://localhost:8761/eureka/apps`).
- Tests use Testcontainers, so Docker must be running for `mvn verify`.

## Working rules

- Every change goes through a pull request reviewed by the reviewer named in the issue. Branch, commit, PR and review conventions: [`.github/templates/`](.github/templates/README.md).
- Enable the commit template once: `git config commit.template .github/templates/.gitmessage`.
- Fill in the Definition of Done in the PR template; move the board card through every stage.
- Never commit `.env`, keys or connection strings with passwords.
