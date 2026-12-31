#!/usr/bin/env bash
# First boot only. Do not regenerate an existing cluster's identity or DB credentials.
set -euo pipefail
cd "$(dirname "$0")"
umask 077
if [[ -e runtime ]]; then
  echo "runtime already exists. Retain it and use up.sh to restart." >&2
  exit 1
fi
mkdir -m 700 runtime
cd runtime
mkdir broker
openssl rand -base64 16 | tr '+/' '-_' | tr -d '=\r' > broker/cluster-id
for name in db-admin db-app pms platform-14 broker/store-pass; do
  openssl rand -hex 32 | tr -d '\r' > "$name"
done
# Local CA for the MagicDNS short name. Keep its signing key off the broker.
openssl req -x509 -newkey rsa:3072 -nodes -sha256 -days 730 \
  -subj '/CN=RoomScanner Machine 5 CA' -addext 'basicConstraints=critical,CA:TRUE' \
  -addext 'keyUsage=critical,keyCertSign,cRLSign' -keyout ca.key -out broker/ca.crt
openssl req -new -newkey rsa:3072 -nodes -subj '/CN=machine5' -keyout tls.key -out tls.csr
printf '%s\n' 'subjectAltName=DNS:machine5' 'extendedKeyUsage=serverAuth' 'basicConstraints=CA:FALSE' > tls.ext
openssl x509 -req -in tls.csr -CA broker/ca.crt -CAkey ca.key -CAcreateserial \
  -out tls.crt -sha256 -days 365 -extfile tls.ext
openssl verify -CAfile broker/ca.crt -verify_hostname machine5 tls.crt
openssl pkcs12 -export -in tls.crt -inkey tls.key -certfile broker/ca.crt \
  -out broker/server.p12 -passout file:broker/store-pass

# Only the encrypted keystore is needed from here on.
rm -f tls.csr tls.key tls.ext
for principal in pms platform-14; do
  cat > "$principal.properties" <<EOF
bootstrap.servers=machine5:9094
security.protocol=SASL_SSL
sasl.mechanism=SCRAM-SHA-512
sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required username="$principal" password="$(cat "$principal")";
ssl.endpoint.identification.algorithm=https
ssl.truststore.type=PEM
ssl.truststore.location=/run/secrets/machine5_ca
EOF
done
# The enclosing directory remains 0700. Compose mounts individual files for non-root UIDs.
chmod 755 broker
printf 'group.id=pms.router\n' >> pms.properties
chmod 444 broker/* db-admin db-app pms.properties
touch ready
