#!/usr/bin/env bash
set -euo pipefail
umask 077
cd /opt/kafka/bin
password=$(od -An -N32 -tx1 /dev/urandom | tr -d ' \n')
plain="org.apache.kafka.common.security.plain.PlainLoginModule required username=\"broker\" password=\"$password\""
cat > /dev/shm/admin.properties <<EOF
security.protocol=SASL_PLAINTEXT
sasl.mechanism=PLAIN
sasl.jaas.config=$plain;
EOF

# The broker, controller and provisioning CLI share an ephemeral loopback credential.
cat > /dev/shm/server.properties <<EOF
process.roles=broker,controller
node.id=1
controller.quorum.voters=1@127.0.0.1:9093
listeners=INTERNAL://127.0.0.1:9092,CONTROLLER://127.0.0.1:9093,TAILNET://:9094
advertised.listeners=INTERNAL://127.0.0.1:9092,TAILNET://machine5:9094
listener.security.protocol.map=INTERNAL:SASL_PLAINTEXT,CONTROLLER:SASL_PLAINTEXT,TAILNET:SASL_SSL
controller.listener.names=CONTROLLER
inter.broker.listener.name=INTERNAL
sasl.mechanism.inter.broker.protocol=PLAIN
sasl.mechanism.controller.protocol=PLAIN
listener.name.internal.sasl.enabled.mechanisms=PLAIN
listener.name.controller.sasl.enabled.mechanisms=PLAIN
listener.name.internal.plain.sasl.jaas.config=$plain user_broker="$password";
listener.name.controller.plain.sasl.jaas.config=$plain user_broker="$password";
listener.name.tailnet.sasl.enabled.mechanisms=SCRAM-SHA-512
listener.name.tailnet.scram-sha-512.sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required;
listener.name.tailnet.ssl.keystore.type=PKCS12
listener.name.tailnet.ssl.keystore.location=/run/broker/server.p12
listener.name.tailnet.ssl.keystore.password=$(cat /run/broker/store-pass)
listener.name.tailnet.ssl.key.password=$(cat /run/broker/store-pass)
authorizer.class.name=org.apache.kafka.metadata.authorizer.StandardAuthorizer
super.users=User:broker
allow.everyone.if.no.acl.found=false
auto.create.topics.enable=false
offsets.topic.replication.factor=1
transaction.state.log.replication.factor=1
transaction.state.log.min.isr=1
log.dirs=/var/lib/kafka/data
log.retention.hours=168
EOF
data=/var/lib/kafka/data
id=$(cat /run/broker/cluster-id)
if [[ -f $data/meta.properties ]]; then
  grep -Fxq "cluster.id=$id" "$data/meta.properties" || { echo 'Cluster ID mismatch' >&2; exit 1; }
elif [[ -n $(ls -A "$data") ]]; then
  echo 'Refusing to format a nonempty data volume' >&2
  exit 1
else
  ./kafka-storage.sh format -t "$id" -c /dev/shm/server.properties
fi
exec ./kafka-server-start.sh /dev/shm/server.properties
