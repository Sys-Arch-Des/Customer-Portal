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
printf '%s\n' "$cp" "$pp" | "${broker[@]}" bash /machine4/provision.sh
for topic in rs.cp.event.favorite.request rs.pp.booking.outcome; do
  "${broker[@]}" /opt/kafka/bin/kafka-topics.sh --bootstrap-server 127.0.0.1:9092 \
    --command-config /dev/shm/admin.properties --create --topic "$topic"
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
"${broker[@]}" bash -seu <<'EOF'
cd /opt/kafka/bin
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
write cp "$cp_topic"
write pp "$pp_topic"
[[ $(read_one cp "$pp_topic") == pp ]]
[[ $(read_one pp "$cp_topic") == cp ]]
echo 'PASS: each identity writes its prefix and reads the contracted partner event'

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
denied cp "$pp_topic" TopicAuthorizationException
denied pp "$cp_topic" TopicAuthorizationException
sed 's/username="cp"/username="pp"/' /dev/shm/cp.properties > /dev/shm/wrong.properties
denied wrong "$pp_topic" SaslAuthenticationException
EOF
