#!/usr/bin/env bash
# Invoked from test-infra.sh inside a temporary project after the Kafka ACL checks.
set -euo pipefail
[[ $COMPOSE_PROJECT_NAME == machine5-test-* ]]
export PMS_IMAGE="roomscanner-pms:$COMPOSE_PROJECT_NAME"
docker build -q -t "$PMS_IMAGE" router
trap 'docker image rm "$PMS_IMAGE" >/dev/null 2>&1 || true' EXIT
db=(docker compose exec -T postgres)
"${db[@]}" psql -X -v ON_ERROR_STOP=1 -U postgres -d pms <router/001-router.sql
"${db[@]}" createdb -U postgres -T pms router_test
"${db[@]}" psql -X -v ON_ERROR_STOP=1 -U postgres -d router_test <tests/fixtures.sql
work=$PWD
if command -v cygpath >/dev/null; then work=$(cygpath -m "$PWD"); fi
net="${COMPOSE_PROJECT_NAME}_default"
docker run --rm --network "$net" --read-only \
  -v "$work/tests:/tests:ro" -v "$work/runtime/db-app:/run/secrets/db_app:ro" \
  -e PYTHONPATH=/app -e PMS_DATABASE_URL=postgresql://postgres:5432/router_test \
  -e PMS_DATABASE_USER=pms_app -e PMS_DATABASE_PASSWORD_FILE=/run/secrets/db_app \
  "$PMS_IMAGE" python /tests/test_router.py
dc=(docker compose -f compose.yaml -f compose.pms.yaml)
"${dc[@]}" up -d --no-deps --wait --wait-timeout 90 pms
probe() {
    # init.sh writes the private client file as the runner. With all capabilities
    # dropped, even container root cannot read another user's mode-0600 file.
    docker run --rm --network "$net" --read-only --user "$(id -u):$(id -g)" --cap-drop ALL \
      -v "$work/runtime/platform-14.properties:/run/secrets/cp_client:ro" \
      -v "$work/runtime/broker/ca.crt:/run/secrets/machine5_ca:ro" "$PMS_IMAGE" python smoke.py
}
probe
first=$("${dc[@]}" ps -q pms | sed -n '1p')
docker stop "$first"
probe
"${dc[@]}" up -d --no-deps --wait --wait-timeout 90 pms
probe
"${dc[@]}" rm -sf pms
