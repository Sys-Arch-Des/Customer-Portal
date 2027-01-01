#!/usr/bin/env bash
# Additional PP topics and the PP -> CP event notification channel (#161).
# Run after provision.sh. No credential changes or consumer group grants.
set -euo pipefail
cd /opt/kafka/bin
admin=(--bootstrap-server 127.0.0.1:9092 --command-config /dev/shm/admin.properties)
internal=(pp.search.top.request pp.search.top.response pp.booking.check.request pp.booking.check.response
  pp.rating.events pp.profile.events)
shared=rs.cp.event.notification
flags=()
for topic in "${internal[@]}" "$shared"; do
  config=()
  case "$topic" in
    pp.rating.events|pp.profile.events) config=(--config cleanup.policy=compact) ;;
  esac
  ./kafka-topics.sh "${admin[@]}" --create --if-not-exists --topic "$topic" \
    --partitions 1 --replication-factor 1 "${config[@]}"
  # Existing topics keep their configuration. Fail before granting access on drift.
  description=$(./kafka-topics.sh "${admin[@]}" --describe --topic "${topic//./[.]}")
  if [[ ! $description =~ PartitionCount:[[:space:]]*1[[:space:]] ||
        ! $description =~ ReplicationFactor:[[:space:]]*1[[:space:]] ]] ||
     { (( ${#config[@]} )) && [[ ! $description =~ cleanup[.]policy=compact([[:space:]]|,[^,[:space:]]+=|$) ]]; }; then
    echo "Unexpected configuration for $topic. Check the existing topic before granting access." >&2
    exit 1
  fi
  if [[ $topic != "$shared" ]]; then
    flags+=(--topic "$topic")
  fi
done
./kafka-acls.sh "${admin[@]}" --add --allow-principal User:pp --resource-pattern-type literal \
  --operation Read --operation Write "${flags[@]}"
./kafka-acls.sh "${admin[@]}" --add --allow-principal User:pp --resource-pattern-type literal \
  --operation Write --topic "$shared"
./kafka-acls.sh "${admin[@]}" --add --allow-principal User:cp --resource-pattern-type literal \
  --operation Read --topic "$shared"
