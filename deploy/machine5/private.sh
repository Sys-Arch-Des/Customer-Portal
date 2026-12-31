#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
[[ -f runtime/ready ]] || { echo 'Initialize or restore Machine 5 first.' >&2; exit 1; }
docker compose up -d --wait --wait-timeout 180 postgres kafka
for principal in pms platform-14; do
  docker compose exec -T kafka bash /machine5/provision.sh "$principal" < "runtime/$principal"
done
docker compose exec -T postgres psql -X -U postgres -d pms -v ON_ERROR_STOP=1 \
  -c 'SELECT code, role, active FROM platform_registry ORDER BY code'
