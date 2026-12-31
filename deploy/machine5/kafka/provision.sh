#!/usr/bin/env bash
# Run inside Machine 5 Kafka. Read one password from stdin, never from argv.
set -euo pipefail
umask 077
principal=$1
case "$principal" in
  pms|platform-14|platform-sq1-pp|platform-sq1-cp) ;;
  *) echo 'Unknown platform. Review D-02 before adding a platform.' >&2; exit 1 ;;
esac
read -r password
[[ $password =~ ^[a-f0-9]{64}$ ]] || exit 1
cd /opt/kafka/bin
admin=(--bootstrap-server 127.0.0.1:9092 --command-config /dev/shm/admin.properties)
config=$(mktemp /dev/shm/scram.XXXXXX)
trap 'rm -f "$config"' EXIT
printf 'SCRAM-SHA-512=iterations=8192,password=%s\n' "$password" > "$config"
./kafka-configs.sh "${admin[@]}" --alter --entity-type users --entity-name "$principal" --add-config-file "$config"
./kafka-acls.sh "${admin[@]}" --add --allow-principal "User:$principal" \
  --operation Read --group "$principal." --resource-pattern-type prefixed
[[ $principal != pms ]] || exit 0

# Section 4.1. Never grant a platform access to another platform's topics.
prefix=rs.pms
outbound=("$prefix.in.$principal.request" "$prefix.out.$principal.response" "$prefix.in.$principal.events")
inbound=("$prefix.in.$principal.response" "$prefix.out.$principal.request" "$prefix.out.$principal.events")
for topic in "${outbound[@]}" "${inbound[@]}"; do
  ./kafka-topics.sh "${admin[@]}" --create --if-not-exists --topic "$topic" \
    --partitions 3 --replication-factor 1 --config retention.ms=604800000
done
grant() {
  local actor=$1 operation=$2
  shift 2
  local topics=()
  for topic in "$@"; do topics+=(--topic "$topic"); done
  ./kafka-acls.sh "${admin[@]}" --add --allow-principal "User:$actor" --operation "$operation" "${topics[@]}"
}
grant "$principal" Write "${outbound[@]}"
grant pms Read "${outbound[@]}"
grant pms Write "${inbound[@]}"
grant "$principal" Read "${inbound[@]}"
