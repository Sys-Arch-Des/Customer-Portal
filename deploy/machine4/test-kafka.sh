#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
export MSYS_NO_PATHCONV=1
export MACHINE4_TAILNET_IP=127.0.0.1 KAFKA_CLUSTER_ID=P3g2FDdfRUCX3pOE1IYWLA REDIS_PASSWORD=unused
dc=(docker compose --env-file .env.example -p "m208-test-$(openssl rand -hex 6)" -f compose.yaml -f test.compose.yaml)
trap '"${dc[@]}" down -v' EXIT
"${dc[@]}" up -d --wait --wait-timeout 120 kafka
broker=("${dc[@]}" exec -T kafka)
cp=$(openssl rand -hex 32)
pp=$(openssl rand -hex 32)
# Simulate an upgrade from prefix Write for CP and a clean install for PP.
"${broker[@]}" /opt/kafka/bin/kafka-acls.sh --bootstrap-server 127.0.0.1:9092 \
  --command-config /dev/shm/admin.properties --add --allow-principal User:cp \
  --operation Write --topic rs.cp. --resource-pattern-type prefixed
printf '%s\n' "$cp" "$pp" | "${broker[@]}" bash /machine4/provision.sh
# Independent sender matrix from contract §3, grouped by operation.
cases=(
  cp:rs.pp.search.request pp:rs.pp.search.response
  cp:rs.pp.rooms.request pp:rs.pp.rooms.response
  cp:rs.pp.booking.request pp:rs.pp.booking.response pp:rs.pp.booking.outcome
  cp:rs.cp.event.favorite.request pp:rs.cp.event.favorite.response
  pp:rs.cp.rating.request cp:rs.cp.rating.response
  pp:rs.cp.customer.request cp:rs.cp.customer.response
  pp:rs.cp.payment.command.request cp:rs.pp.payment.command.response cp:rs.pp.payment.command.result
)
for entry in "${cases[@]}"; do
  "${broker[@]}" /opt/kafka/bin/kafka-topics.sh --bootstrap-server 127.0.0.1:9092 \
    --command-config /dev/shm/admin.properties --create --topic "${entry#*:}"
done

# CP-internal event topics (M2-30); running the script twice must be harmless.
"${broker[@]}" bash /machine4/provision-cp-internal.sh > /dev/null
"${broker[@]}" bash /machine4/provision-cp-internal.sh > /dev/null

for run in 1 2; do
  "${broker[@]}" bash /machine4/provision-pp-topics.sh > /dev/null
done

# A recreated container must still have its users, ACLs and topics.
"${dc[@]}" up -d --force-recreate --wait --wait-timeout 120 kafka
printf '%s\n' "$cp" "$pp" | "${broker[@]}" bash -c '
  set -euo pipefail
  umask 077
  cd /opt/kafka/bin
  for user in cp pp; do
    read -r password
    cat > "/dev/shm/$user.properties" <<EOF
security.protocol=SASL_PLAINTEXT
sasl.mechanism=SCRAM-SHA-512
sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required username="$user" password="$password";
EOF
  done
'
"${broker[@]}" bash -seu -- "${cases[@]}" <<'EOF'
cd /opt/kafka/bin
for topic in rs.cp.identity.contact.response rs.cp.payment.checkout.response rs.cp.payment.checkout.request; do
  config=$(./kafka-configs.sh --bootstrap-server 127.0.0.1:9092 --command-config /dev/shm/admin.properties \
    --entity-type topics --entity-name "$topic" --describe)
  [[ $config == *retention.ms=900000* && $config == *segment.ms=300000* ]]
done
echo 'PASS: shorter retention for CP-only request/reply topics survives restart'
write() {
  echo "$1" | timeout 40 ./kafka-console-producer.sh --bootstrap-server machine4:9094 \
    --producer.config "/dev/shm/$1.properties" --sync --topic "$2"
}
read_one() {
  timeout 40 ./kafka-console-consumer.sh --bootstrap-server machine4:9094 \
    --consumer.config "/dev/shm/$1.properties" --group "rs.$1.check" \
    --topic "$2" --from-beginning --max-messages 1 --timeout-ms 20000
}
cp_topic=rs.cp.event.favorite.request
pp_topic=rs.pp.booking.outcome
for entry in "$@"; do
  if ! log=$(write "${entry%%:*}" "${entry#*:}" 2>&1) || [[ $log == *Exception* || $log == *ERROR* ]]; then
    echo "FAIL: expected successful write for $entry" >&2
    exit 1
  fi
  echo "PASS: $entry"
done
[[ $(read_one cp "$pp_topic") == pp ]]
[[ $(read_one pp "$cp_topic") == cp ]]
echo 'PASS: each identity reads a contracted partner event'

# Some console producer versions log a send failure but still exit zero.
denied() {
  local result
  result=$(write "$1" "$2" 2>&1) || true
  if [[ $result != *"$3"* ]]; then
    echo "Expected $3 for $1 on $2" >&2
    exit 1
  fi
  echo "PASS: $1 on $2 returned $3"
}
internal=(rs.cp.{payment,booking,rating,identity,membership}.events
  rs.cp.{identity.contact,booking.quote,booking.order,booking.binding,payment.checkout,payment.refund}.{request,response})
for topic in "${internal[@]}"; do
  if ! log=$(write cp "$topic" 2>&1) || [[ $log == *Exception* || $log == *ERROR* ]]; then
    echo "FAIL: expected successful write for cp:$topic" >&2
    exit 1
  fi
  echo "PASS: cp:$topic"
done
[[ $(read_one cp rs.cp.booking.events) == cp ]]
[[ $(read_one cp rs.cp.rating.events) == cp ]]
echo 'PASS: CP reads its internal review events'
echo 'PASS: CP reads its internal booking events'
# CP services must use rs.cp.* consumer groups (Booking rs.cp.booking, Rating rs.cp.rating); a bare group is denied.
result=$(timeout 40 ./kafka-console-consumer.sh --bootstrap-server machine4:9094 \
  --consumer.config /dev/shm/cp.properties --group rating-service --topic rs.cp.booking.events \
  --from-beginning --max-messages 1 --timeout-ms 10000 2>&1) || true
if [[ $result != *GroupAuthorizationException* ]]; then
  echo 'Expected GroupAuthorizationException for cp in group rating-service' >&2
  exit 1
fi
echo 'PASS: cp in group rating-service returned GroupAuthorizationException'
for topic in "${internal[@]}"; do
  denied pp "$topic" TopicAuthorizationException
done
[[ $(read_one cp rs.cp.identity.contact.response) == cp ]]
result=$(read_one pp rs.cp.identity.contact.response 2>&1) || true
if [[ $result != *TopicAuthorizationException* ]]; then
  echo 'FAIL: expected TopicAuthorizationException for PP reading customer contact replies' >&2
  exit 1
fi
echo 'PASS: PP cannot read customer contact replies'
[[ $(read_one cp rs.cp.booking.binding.response) == cp ]]
for topic in pp.rating.events pp.profile.events; do
  printf 'provider-1:updated\n' | timeout 40 ./kafka-console-producer.sh --bootstrap-server machine4:9094 \
    --producer.config /dev/shm/pp.properties --sync --topic "$topic" \
    --property parse.key=true --property key.separator=:
  [[ $(read_one pp "$topic") == updated ]]
  denied cp "$topic" TopicAuthorizationException
done
for topic in pp.search.top.request pp.search.top.response pp.booking.check.request pp.booking.check.response; do
  write pp "$topic"
  [[ $(read_one pp "$topic") == pp ]]
  denied cp "$topic" TopicAuthorizationException
done
write pp rs.cp.event.notification
[[ $(read_one cp rs.cp.event.notification) == pp ]]
denied cp rs.cp.event.notification TopicAuthorizationException
denied cp "$pp_topic" TopicAuthorizationException
denied pp "$cp_topic" TopicAuthorizationException
denied cp rs.cp.rating.request TopicAuthorizationException
denied pp rs.pp.search.request TopicAuthorizationException
sed 's/username="cp"/username="pp"/' /dev/shm/cp.properties > /dev/shm/wrong.properties
denied wrong "$pp_topic" SaslAuthenticationException
EOF
