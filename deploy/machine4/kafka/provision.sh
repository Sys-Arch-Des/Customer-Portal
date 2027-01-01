#!/usr/bin/env bash
# Run inside the broker. Pass CP then PP passwords as two lines on stdin.
set -euo pipefail
umask 077
cd /opt/kafka/bin
admin=(--bootstrap-server 127.0.0.1:9092 --command-config /dev/shm/admin.properties)
# Contract §3. Keep the topic inventory and directional ACLs together.
pp_to_cp=(
  rs.pp.search.response rs.pp.rooms.response rs.pp.booking.response rs.pp.booking.outcome
  rs.cp.event.favorite.response rs.cp.rating.request rs.cp.customer.request rs.cp.payment.command.request
)
cp_to_pp=(
  rs.pp.search.request rs.pp.rooms.request rs.pp.booking.request rs.cp.event.favorite.request
  rs.cp.rating.response rs.cp.customer.response rs.pp.payment.command.response rs.pp.payment.command.result
)

ensure_topics() {
  local existing topic
  existing=$(./kafka-topics.sh "${admin[@]}" --list)
  for topic in "${pp_to_cp[@]}" "${cp_to_pp[@]}"; do
    if ! grep -Fxq -- "$topic" <<< "$existing"; then
      ./kafka-topics.sh "${admin[@]}" --create --if-not-exists --topic "$topic" \
        --partitions 1 --replication-factor 1
    fi
  done
}

# Existing broker with credentials and ACLs already configured.
if [[ $# == 1 && $1 == --topics-only ]]; then
  ensure_topics
  exit 0
elif [[ $# != 0 ]]; then
  echo 'Usage: provision.sh [--topics-only]' >&2
  exit 2
fi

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

grant_direction() {
  local sender=$1 receiver=$2 topic
  local -a flags=()
  shift 2
  for topic in "$@"; do
    flags+=(--topic "$topic")
  done
  ./kafka-acls.sh "${admin[@]}" --add --allow-principal "User:$sender" --operation Write "${flags[@]}"
  ./kafka-acls.sh "${admin[@]}" --add --allow-principal "User:$receiver" --operation Read "${flags[@]}"
}
grant_direction pp cp "${pp_to_cp[@]}"
grant_direction cp pp "${cp_to_pp[@]}"
ensure_topics
