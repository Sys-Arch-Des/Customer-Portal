# Machines 1–3 on the Squad 7 tailnet (M2-08)

Each laptop keeps its personal Tailscale login. The laptop's Docker stack adds one extra Tailscale container that joins the tailnet as a separate tagged node. Only that node carries the deployment tag, so your own device keeps the access it has now, including SSH to Machine 4 for admins.

| Machine | Owner | Node | Tag | Tailnet ports → container |
|---|---|---|---|---|
| 1 | Dinh | `cp-m1` | `tag:cp-backend` | 5432 → `postgres-shared`, 5433 → `identity-shard-vn`, 5435 → `review-shard-1` |
| 2 | Tri | `cp-m2` | `tag:cp-backend` | 5434 → `identity-shard-th`, 5436 → `review-shard-2` |
| 3 | Long | `cp-m3` | `tag:cp-frontend` | 80 → `frontend` |

The forwards are in `serve/m1.json`, `serve/m2.json` and `serve/m3.json`. The node runs in userspace mode, so it needs no TUN device or extra privileges. Host ports stay bound to `127.0.0.1`. The tailnet policy decides who reaches each port. `tag:cp-backend` nodes reach each other and Kafka, Eureka and the Gateways on Machine 4. `tag:cp-frontend` reaches only ports 443 and 8080 on Machine 4. Team 14 members reach both tags.

## 1. Check Docker resources

Run from the repo root with Docker running, then paste the printed table into issue #32.

```sh
infra/tailnet/check-docker.sh m1                                          # macOS or Linux
powershell -ExecutionPolicy Bypass -File infra\tailnet\check-docker.ps1 -Machine m2   # Windows
```

| Machine | Minimum Docker RAM | Minimum free disk |
|---|---:|---:|
| m1 | 8 GB | 30 GB |
| m2 | 4 GB | 20 GB |
| m3 | 2 GB | 10 GB |

Minimums are decimal GB (10^9 bytes) and are compared with the exact byte counts, so 3.95 GB fails a 4 GB minimum even though the table shows 4.0 GB. Free disk is the smaller of the Docker VM's free space and the free space on the drive you run the check from. If RAM fails, raise **Settings → Resources → Memory** in Docker Desktop.

`tests/test-check-docker.sh` and `tests/test-check-docker.ps1` test both scripts at and just below each minimum with a stub `docker` command. CI runs them in bash, PowerShell 7 and Windows PowerShell 5.1.

## 2. Get a one-time key

Ask Dinh (tailnet admin) for a key. It is tagged, pre-authorized, single-use and expires after one day. It arrives through a private channel, never in chat, a commit or an issue. Add these lines to your local `.env`, which is never committed. Use your machine (`m1`, `m2` or `m3`) and `tag:cp-frontend` on `m3`. Keep comments off these lines, because `infra/smoke-test.sh` reads values verbatim. Remove `TAILNET_AUTHKEY` after the first successful start.

```sh
TAILNET_MACHINE=m2
TAILNET_TAG=tag:cp-backend
TAILNET_AUTHKEY=tskey-auth-...
```

The node state is kept in the `tailnet_state` volume. Later starts need no key. Running `docker compose down -v` deletes the state, and the next start needs a new key.

## 3. Start the stack with the node

```sh
# Machine 1
docker compose -f infra/docker-compose.yml -f infra/tailnet/compose.tailnet.yml --env-file .env up -d --wait postgres-shared identity-shard-vn review-shard-1 tailnet
# Machine 2
docker compose -f infra/docker-compose.yml -f infra/tailnet/compose.tailnet.yml --env-file .env up -d --wait identity-shard-th review-shard-2 tailnet
# Machine 3
docker compose -f infra/docker-compose.yml -f infra/tailnet/compose.tailnet.yml --env-file .env --profile apps up -d --build --wait --no-deps frontend tailnet
```

Machine 3 starts the SPA without a local Gateway. Until M2-47 points it at the CP Gateway on Machine 4, it serves the UI only and `/api` requests fail. Set `M3_GATEWAY_UPSTREAM` in `.env` to use another Gateway. The SPA has a health check, so `--wait` fails if Nginx cannot start. CI starts it this way and expects HTTP 200.

If a host port is taken on your laptop, override its `*_HOST_PORT` in `.env`. The tailnet ports in the table do not change.

## 4. Verify

```sh
docker compose -f infra/docker-compose.yml -f infra/tailnet/compose.tailnet.yml --env-file .env exec tailnet tailscale status
docker compose -f infra/docker-compose.yml -f infra/tailnet/compose.tailnet.yml --env-file .env exec tailnet tailscale serve status
```

The node should appear as `cp-m1`, `cp-m2` or `cp-m3` with `tagged-devices` as its owner. On Machine 3, `http://cp-m3/` from another Team 14 laptop should return the RoomScanner page (HTTP 200). From another Team 14 laptop, connect with a service role, for example `psql -h cp-m2 -p 5434 -U identity_service -d identity_shard_th`.

Outbound connections from these containers to Machine 4 or another machine, such as JDBC to `cp-m2` or Kafka on `machine4:9094`, go through the laptop's own Tailscale login on Docker Desktop. M2-47 decides how deployed services address each other.
