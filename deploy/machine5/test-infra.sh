#!/usr/bin/env bash
# Run in a disposable directory on Linux. No cloud, partner traffic or Tailscale required.
set -euo pipefail
cd "$(dirname "$0")"
work=$(mktemp -d)
export COMPOSE_PROJECT_NAME="machine5-test-$(openssl rand -hex 6 | tr -d '\r')"
cp -r init.sh verify-host.sh compose.yaml compose.pms.yaml router tests kafka postgres "$work/"
cd "$work"
export COMPOSE_FILE=compose.yaml
trap 'docker compose down --remove-orphans -v; rm -rf "$work"' EXIT
# All test clients run inside the private Compose network.
sed -i '/^    ports:/d' compose.yaml
bash init.sh
docker compose up -d --wait --wait-timeout 180
broker=(docker compose exec -T kafka)
for principal in pms platform-14; do
  "${broker[@]}" bash /machine5/provision.sh "$principal" < "runtime/$principal"
done
docker compose up -d --force-recreate --wait --wait-timeout 180
bash verify-host.sh
for principal in pms platform-14; do
  sed 's|/run/secrets/machine5_ca|/run/broker/ca.crt|' "runtime/$principal.properties" |
    "${broker[@]}" bash -c 'umask 077; cat > "/dev/shm/$1.properties"' -- "$principal"
done
"${broker[@]}" bash -s <<'CHECK'
set -euo pipefail
cd /opt/kafka/bin
./kafka-topics.sh --bootstrap-server machine5:9094 --command-config /dev/shm/platform-14.properties --list |
  grep -c '^rs\.pms\.' | grep -Fx 6
send() {
  printf '%s\n' ping | ./kafka-console-producer.sh --bootstrap-server machine5:9094 \
    --producer.config "/dev/shm/$1.properties" --topic "$2" --sync
}
send platform-14 rs.pms.in.platform-14.request
./kafka-console-consumer.sh --bootstrap-server machine5:9094 --consumer.config /dev/shm/pms.properties \
  --topic rs.pms.in.platform-14.request --group pms.router --from-beginning --max-messages 1 --timeout-ms 30000 | grep -Fx ping
send platform-14 rs.pms.in.platform-14.response > /dev/shm/denied.log 2>&1 || true
grep -Ei 'TopicAuthorizationException|not authorized to access topics' /dev/shm/denied.log
CHECK
bash tests/disposable.sh
