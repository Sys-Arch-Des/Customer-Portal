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

## Repository layout

```
backend/            Maven multi-module (Spring Boot 3.5.16, Spring Cloud 2025.0.3, Java 21)
  cp-messaging/       shared Kafka envelope, reply and retry policy (contract §1.3, D1)
  discovery-server/   Netflix Eureka with basic auth (BE-U06)
  api-gateway/        Spring Cloud Gateway: routes, rate limit, login circuit breaker, 503 fallback
  *-service/          seven CP microservices, each with controller / service / repository layers
frontend/           React + TypeScript + Vite SPA (pages, modules, headless, shared; see frontend/ARCHITECTURE.md)
infra/              local Docker Compose: Postgres cluster + 4 shards, 4 Redis, Kafka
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
cp .env.example .env                                     # fill in passwords
docker compose -f infra/docker-compose.yml --env-file .env up -d   # infrastructure
cd backend && mvn -q -DskipTests package                 # build all services
java -jar discovery-server/target/discovery-server-*.jar # then the gateway and services
cd frontend && npm install && npm run dev                # SPA on http://localhost:5173
```

Or everything in containers: `docker compose -f infra/docker-compose.yml --env-file .env --profile apps up -d --build`.

Smoke check: `curl -u eureka:<password> http://localhost:8761/eureka/apps` lists registered services.

## Working rules

- Every change goes through a pull request reviewed by the reviewer named in the issue. Branch, commit, PR and review conventions: [`.github/templates/`](.github/templates/README.md).
- Enable the commit template once: `git config commit.template .github/templates/.gitmessage`.
- Fill in the Definition of Done in the PR template; move the board card through every stage.
- Never commit `.env`, keys or connection strings with passwords.
