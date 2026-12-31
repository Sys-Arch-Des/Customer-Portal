#!/usr/bin/env bash
# Run once as root on the host. Never load production secrets into this project.
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
[[ $(pwd -P) == /opt/machine5-fixture ]]
[[ ! -e runtime && ! -e .env ]]
export COMPOSE_PROJECT_NAME=machine5-fixture
[[ -z $(docker ps -aq --filter label=com.docker.compose.project=machine5-fixture) ]]
[[ -z $(docker volume ls -q --filter label=com.docker.compose.project=machine5-fixture) ]]
# Materialize the standalone project in this test-only directory.
sed -i -e 's/^name: machine5$/name: machine5-fixture/' -e 's/19094:9094/19095:9095/' compose.yaml
sed -i 's/:9094/:9095/g' init.sh kafka/start.sh router/main.py verify-host.sh
sed -i 's/pms|platform-14|/fixture-pp|pms|platform-14|/' kafka/provision.sh
sed -i 's/for name in db-admin/for name in fixture-pp db-admin/; s/for principal in pms platform-14/for principal in pms platform-14 fixture-pp/' init.sh
chmod 755 kafka postgres fixture
chmod 644 kafka/*.sh postgres/*.sql fixture/provider.py
grep -q '127.0.0.1:19095:9095' compose.yaml
grep -q 'machine5:9095' router/main.py
grep -q 'machine5:9095' kafka/start.sh
echo 'PMS_IMAGE=roomscanner-pms:fixture-9095' >.env
bash init.sh >init.log 2>&1
chmod 444 runtime/fixture-pp.properties
docker build -t roomscanner-pms:fixture-9095 router >build.log 2>&1
bash private.sh >private.log 2>&1
docker compose exec -T kafka bash /machine5/provision.sh fixture-pp <runtime/fixture-pp >provider-acl.log 2>&1
db=(docker compose exec -T postgres psql -X -v ON_ERROR_STOP=1 -U postgres -d pms)
"${db[@]}" <router/001-router.sql
"${db[@]}" <<'SQL'
BEGIN;
INSERT INTO platform_registry (code,squad,role,active) VALUES ('fixture-pp','fixture','PP',true);
INSERT INTO partner_grant(origin,source,operation) VALUES
 ('platform-14','fixture-pp','pms.rooms.search'),
 ('platform-14','fixture-pp','pms.rooms.get');
COMMIT;
SQL
dc=(docker compose -f compose.yaml -f compose.pms.yaml -f fixture/compose.yaml)
"${dc[@]}" up -d --no-deps --pull never --wait --wait-timeout 90 pms inventory
"${dc[@]}" ps --format '{{.Name}} {{.Status}} {{.Ports}}'
bash fixture/client.sh publish
bash fixture/client.sh probe
