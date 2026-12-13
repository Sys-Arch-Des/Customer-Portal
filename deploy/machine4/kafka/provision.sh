#!/usr/bin/env bash
# Run inside the broker. Pass CP then PP passwords as two lines on stdin.
set -euo pipefail
umask 077
cd /opt/kafka/bin
admin=(--bootstrap-server 127.0.0.1:9092 --command-config /dev/shm/admin.properties)
IFS= read -r cp
IFS= read -r pp
if [[ ! $cp =~ ^[a-f0-9]{64}$ || ! $pp =~ ^[a-f0-9]{64}$ || $cp == "$pp" ]]; then
  echo 'Expected two distinct passwords from openssl rand -hex 32' >&2
  exit 1
fi

config=$(mktemp /dev/shm/scram.XXXXXX)
trap 'rm -f "$config"' EXIT
for team in cp pp; do
  # Keep credentials out of Compose, shell arguments, and command output.
  printf 'SCRAM-SHA-512=iterations=8192,password=%s\n' "${!team}" > "$config"
  ./kafka-configs.sh "${admin[@]}" --alter --entity-type users --entity-name "$team" \
    --add-config-file "$config"
  # Retire the old prefix grant on existing brokers as well as fresh installs.
  ./kafka-acls.sh "${admin[@]}" --remove --force --allow-principal "User:$team" \
    --operation Write --topic "rs.$team." --resource-pattern-type prefixed
  ./kafka-acls.sh "${admin[@]}" --add --allow-principal "User:$team" \
    --operation Read --group "rs.$team." --resource-pattern-type prefixed
done

# Contract §3 names the operation owner. Grant each direction once, by sender.
grant_direction() {
  local sender=$1 receiver=$2
  shift 2
  ./kafka-acls.sh "${admin[@]}" --add --allow-principal "User:$sender" --operation Write "$@"
  ./kafka-acls.sh "${admin[@]}" --add --allow-principal "User:$receiver" --operation Read "$@"
}
grant_direction pp cp \
  --topic rs.pp.search.response --topic rs.pp.rooms.response --topic rs.pp.booking.response \
  --topic rs.pp.booking.outcome --topic rs.cp.event.favorite.response --topic rs.cp.rating.request \
  --topic rs.cp.customer.request --topic rs.cp.payment.command.request
grant_direction cp pp \
  --topic rs.pp.search.request --topic rs.pp.rooms.request --topic rs.pp.booking.request \
  --topic rs.cp.event.favorite.request --topic rs.cp.rating.response --topic rs.cp.customer.response \
  --topic rs.pp.payment.command.response --topic rs.pp.payment.command.result
