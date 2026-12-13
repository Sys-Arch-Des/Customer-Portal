#!/usr/bin/env bash
set -euo pipefail
umask 077

# Single-node KRaft. The controller and administrative listener never leave
# loopback. Generate their shared password in RAM on every container start.
password=$(od -An -N32 -tx1 /dev/urandom | tr -d ' \n')
plain="org.apache.kafka.common.security.plain.PlainLoginModule required username=\"broker\" password=\"$password\""
cat > /dev/shm/broker.jaas <<EOF
internal.KafkaServer { $plain user_broker="$password"; };
controller.KafkaServer { $plain user_broker="$password"; };
tailnet.KafkaServer { org.apache.kafka.common.security.scram.ScramLoginModule required; };
EOF
cat > /dev/shm/admin.properties <<EOF
security.protocol=SASL_PLAINTEXT
sasl.mechanism=PLAIN
sasl.jaas.config=$plain;
EOF
export KAFKA_OPTS="-Djava.security.auth.login.config=/dev/shm/broker.jaas"
exec /etc/kafka/docker/run
