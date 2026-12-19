#!/usr/bin/env bash
# Smoke test for the local Customer Portal stack (M2-05, TW-U01).
#   infra/smoke-test.sh          # after: docker compose -f infra/docker-compose.yml --env-file .env up -d --build
# Add --profile apps to the compose command first to also check that every service registered and ran Flyway.
# Prints one line per check and exits non-zero if any check fails. Never prints passwords.
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ENV_FILE="${ENV_FILE:-$ROOT/.env}"
[ -f "$ENV_FILE" ] || { echo "missing $ENV_FILE (cp .env.example .env)"; exit 2; }
# Read .env as data (KEY=value lines), not as a shell script, and refuse passwords Compose would mangle.
while IFS= read -r line || [ -n "$line" ]; do
  case "$line" in ''|'#'*) continue ;; esac
  key="${line%%=*}"; value="${line#*=}"
  case "$key" in *[!A-Za-z0-9_]*|'') echo "invalid line in $ENV_FILE: $key"; exit 2 ;; esac
  case "$key" in
    *PASSWORD) case "$value" in *[!A-Za-z0-9_-]*|'')
      echo "$key must use only letters, digits, _ and - (see .env.example)"; exit 2 ;; esac ;;
  esac
  export "$key=$value"
done < "$ENV_FILE"

COMPOSE=(docker compose -f "$ROOT/infra/docker-compose.yml" --env-file "$ENV_FILE")
EUREKA_URL="http://localhost:${EUREKA_HOST_PORT:-8761}"
GATEWAY_URL="http://localhost:${GATEWAY_HOST_PORT:-8080}"
failures=0

pass() { printf 'PASS  %s\n' "$1"; }
fail() { printf 'FAIL  %s\n' "$1"; failures=$((failures + 1)); }
check() { local name="$1"; shift; if "$@" > /dev/null 2>&1 < /dev/null; then pass "$name"; else fail "$name"; fi; }

# Runs SQL inside a Postgres container as the given role, using the role's own password.
psql_as() {
  local service="$1" role="$2" password="$3" database="$4" sql="$5"
  "${COMPOSE[@]}" exec -T -e PGPASSWORD="$password" "$service" \
    psql -h localhost -U "$role" -d "$database" -tAc "$sql" < /dev/null
}

echo "== Containers"
for service in postgres-shared identity-shard-vn identity-shard-th review-shard-1 review-shard-2 \
               revocation-redis ratelimit-redis routing-redis rating-cache-redis kafka discovery-server api-gateway; do
  health="$(docker inspect -f '{{.State.Health.Status}}' "$("${COMPOSE[@]}" ps -q "$service" 2>/dev/null)" 2>/dev/null)"
  if [ "$health" = "healthy" ]; then pass "$service is healthy"; else fail "$service is ${health:-not running}"; fi
done

echo "== Ports (squad plan)"
check "Gateway answers on ${GATEWAY_URL} (container port 8080)" curl -fsS "$GATEWAY_URL/actuator/health"
check "Eureka answers on ${EUREKA_URL} (container port 8761)" curl -fsS "$EUREKA_URL/actuator/health"
check "Gateway container listens on 8080" "${COMPOSE[@]}" exec -T api-gateway curl -fsS http://localhost:8080/actuator/health
check "Eureka container listens on 8761" "${COMPOSE[@]}" exec -T discovery-server curl -fsS http://localhost:8761/actuator/health

echo "== Eureka basic auth (BE-U06)"
anonymous="$(curl -s -o /dev/null -w '%{http_code}' "$EUREKA_URL/eureka/apps")"
[ "$anonymous" = "401" ] && pass "anonymous registry read refused (401)" || fail "anonymous registry read returned $anonymous"
register="$(curl -s -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' \
  -d '{"instance":{"instanceId":"smoke","hostName":"smoke","app":"SMOKE","ipAddr":"127.0.0.1","status":"UP","port":{"$":8999,"@enabled":"true"},"dataCenterInfo":{"@class":"com.netflix.appinfo.InstanceInfo$DefaultDataCenterInfo","name":"MyOwn"}}}' \
  "$EUREKA_URL/eureka/apps/SMOKE")"
[ "$register" = "401" ] && pass "unregistered client cannot register (401)" || fail "anonymous registration returned $register"
check "client with credentials reads the registry" curl -fsS -u "$EUREKA_USER:$EUREKA_PASSWORD" "$EUREKA_URL/eureka/apps"

echo "== PostgreSQL databases and roles"
databases="$(psql_as postgres-shared postgres "$POSTGRES_PASSWORD" postgres 'SELECT datname FROM pg_database' 2>/dev/null)"
for db in identity_directory review_directory membership_db booking_db payment_db notification_db; do
  grep -qx "$db" <<< "$databases" && pass "shared cluster has $db" || fail "shared cluster is missing $db"
done
OWNS="SELECT pg_get_userbyid(datdba) = current_user FROM pg_database WHERE datname = current_database()"
owns() {  # service role password database
  [ "$(psql_as "$1" "$2" "$3" "$4" "$OWNS" 2>/dev/null)" = "t" ] && pass "$2 owns $4" || fail "$2 does not own $4"
}
# Prints PASS only when PostgreSQL refuses the role at the database level, not on any other error.
refused() {  # service role password database
  local output
  output="$(psql_as "$1" "$2" "$3" "$4" 'SELECT 1' 2>&1)"
  if grep -q 'permission denied for database' <<< "$output"; then
    pass "$2 is refused by $4"
  else
    fail "$2 must get 'permission denied for database' on $4"
  fi
}
owns identity-shard-vn identity_service "$IDENTITY_DB_PASSWORD" identity_shard_vn
owns identity-shard-th identity_service "$IDENTITY_DB_PASSWORD" identity_shard_th
owns review-shard-1 rating_service "$RATING_DB_PASSWORD" review_shard_1
owns review-shard-2 rating_service "$RATING_DB_PASSWORD" review_shard_2
refused identity-shard-vn identity_service "$IDENTITY_DB_PASSWORD" postgres

while read -r role password db other; do
  owns postgres-shared "$role" "$password" "$db"
  refused postgres-shared "$role" "$password" "$other"
done <<EOF
identity_service $IDENTITY_DB_PASSWORD identity_directory booking_db
rating_service $RATING_DB_PASSWORD review_directory identity_directory
membership_event_service $MEMBERSHIP_DB_PASSWORD membership_db identity_directory
booking_service $BOOKING_DB_PASSWORD booking_db payment_db
booking_service $BOOKING_DB_PASSWORD booking_db postgres
payment_service $PAYMENT_DB_PASSWORD payment_db booking_db
notification_service $NOTIFICATION_DB_PASSWORD notification_db identity_directory
EOF

echo "== Redis roles"
for service in revocation-redis ratelimit-redis routing-redis rating-cache-redis; do
  check "$service answers PING" "${COMPOSE[@]}" exec -T "$service" redis-cli ping
done

echo "== Kafka (KRaft)"
check "KRaft quorum has a leader" "${COMPOSE[@]}" exec -T kafka \
  /opt/kafka/bin/kafka-metadata-quorum.sh --bootstrap-server localhost:9092 describe --status
check "host listener localhost:${KAFKA_HOST_PORT:-9094} accepts connections" nc -z localhost "${KAFKA_HOST_PORT:-9094}"
smoke_value="smoke-$(date +%s)"
"${COMPOSE[@]}" exec -T kafka sh -c "echo $smoke_value | /opt/kafka/bin/kafka-console-producer.sh \
  --bootstrap-server localhost:9092 --topic cp.smoke-test" > /dev/null 2>&1
consumed="$("${COMPOSE[@]}" exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
  --topic cp.smoke-test --from-beginning --timeout-ms 10000 2>/dev/null < /dev/null)"
grep -qx "$smoke_value" <<< "$consumed" && pass "message produced and consumed on cp.smoke-test" \
  || fail "message not consumed from cp.smoke-test"

# -a also lists exited containers, so a service that crashed is reported instead of silently skipped.
if [ -n "$("${COMPOSE[@]}" --profile apps ps -a -q booking-service 2>/dev/null)" ]; then
  echo "== Services (profile apps)"
  for service in identity-service search-catalogue-service rating-service membership-event-service \
                 booking-service payment-service notification-service; do
    id="$("${COMPOSE[@]}" --profile apps ps -a -q "$service" 2>/dev/null)"
    health="$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$id" 2>/dev/null)"
    if [ "$health" = "healthy" ]; then pass "$service is healthy"; else fail "$service is ${health:-not created}"; fi
  done
  # Eureka refreshes its read cache every 30 s, so a service that just became healthy may not be listed yet.
  registered=0
  for _ in $(seq 1 30); do
    registry="$(curl -fsS -u "$EUREKA_USER:$EUREKA_PASSWORD" -H 'Accept: application/json' "$EUREKA_URL/eureka/apps")"
    registered="$(python3 -c '
import json, sys
apps = json.load(sys.stdin)["applications"]["application"]
print(sum(1 for a in apps if a["name"].endswith("-SERVICE")))
' <<< "$registry" 2>/dev/null || echo 0)"
    [ "$registered" -ge 7 ] && break
    sleep 3
  done
  while read -r app port role password db; do
    port_seen="$(python3 -c '
import json, sys
apps = json.load(sys.stdin)["applications"]["application"]
print(" ".join(str(i["port"]["$"]) for a in apps if a["name"] == sys.argv[1] for i in a["instance"]))
' "$app" <<< "$registry" 2>/dev/null)"
    [ "$port_seen" = "$port" ] && pass "$app registered in Eureka on port $port" || fail "$app registration port: ${port_seen:-missing}"
    if [ "$role" != "-" ]; then
      version="$(psql_as postgres-shared "$role" "$password" "$db" \
        "SELECT count(*) FROM flyway_schema_history WHERE version = '1' AND success" 2>/dev/null)"
      [ "$version" = "1" ] && pass "Flyway baseline applied in $db" || fail "Flyway baseline missing in $db"
    fi
  done <<EOF
IDENTITY-SERVICE 8001 identity_service $IDENTITY_DB_PASSWORD identity_directory
SEARCH-CATALOGUE-SERVICE 8002 - - -
RATING-SERVICE 8003 rating_service $RATING_DB_PASSWORD review_directory
MEMBERSHIP-EVENT-SERVICE 8004 membership_event_service $MEMBERSHIP_DB_PASSWORD membership_db
BOOKING-SERVICE 8005 booking_service $BOOKING_DB_PASSWORD booking_db
PAYMENT-SERVICE 8006 payment_service $PAYMENT_DB_PASSWORD payment_db
NOTIFICATION-SERVICE 8007 notification_service $NOTIFICATION_DB_PASSWORD notification_db
EOF
  payment_tables="$(psql_as postgres-shared payment_service "$PAYMENT_DB_PASSWORD" payment_db \
    "SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_name IN
     ('payment_transaction','payment_gateway_event')" 2>/dev/null)"
  [ "$payment_tables" = "2" ] && pass "Payment core tables ready in payment_db" || fail "Payment core tables missing"
  for n in 1 2; do
    relations="$(psql_as "review-shard-$n" rating_service "$RATING_DB_PASSWORD" "review_shard_$n" \
      "SELECT count(*) FROM information_schema.tables WHERE table_schema='public'
       AND (table_name, table_type) IN (('review','VIEW'),('archived_review','BASE TABLE'))" 2>/dev/null)"
    [ "$relations" = "2" ] && pass "Review view and archive table ready on shard $n" || fail "Review storage missing on shard $n"
  done
  booking_tables="$(psql_as postgres-shared booking_service "$BOOKING_DB_PASSWORD" booking_db \
    "SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_name IN
     ('booking_quote','booking_order','booking_status_history','idempotency_record','partner_request')" 2>/dev/null)"
  [ "$booking_tables" = "5" ] && pass "Booking core tables ready in booking_db" || fail "Booking core tables missing"
fi

echo
if [ "$failures" -eq 0 ]; then echo "Smoke test passed"; else echo "Smoke test failed: $failures check(s)"; fi
exit $(( failures > 0 ))
