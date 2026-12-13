#!/usr/bin/env bash
# Read-only checks on the VM before replacing a broker container.
set -euo pipefail
cd "$(dirname "$0")"
if [[ $(sysctl -n net.ipv4.ip_nonlocal_bind) != 1 ]]; then
  echo 'Install the Machine 4 early-bind sysctl before deploying Kafka. See README.md.' >&2
  exit 1
fi
ip=$(tailscale ip -4)
if [[ ! $ip =~ ^100\.([0-9]+)\.[0-9]+\.[0-9]+$ ]] || (( BASH_REMATCH[1] < 64 || BASH_REMATCH[1] > 127 )); then
  echo 'Machine 4 needs a Tailscale IPv4 address.' >&2
  exit 1
fi
# Inspect the rendered binding without printing other Compose values.
docker compose config --format json | python3 -c '
import json, sys
ports = json.load(sys.stdin)["services"]["kafka"]["ports"]
if len(ports) != 1 or ports[0].get("host_ip") != sys.argv[1] or ports[0]["target"] != 9094 or str(ports[0]["published"]) != "9094":
    sys.exit("Set MACHINE4_TAILNET_IP to the current tailscale ip -4 value")
' "$ip"

id=$(docker compose ps --all --quiet kafka)
if [[ -n $id ]]; then
  if ! docker exec "$id" grep -Fxq 'log.dirs=/var/lib/kafka/data' /opt/kafka/config/server.properties ||
     ! docker inspect --format '{{range .Mounts}}{{println .Destination}}{{end}}' "$id" |
       grep -Fx /var/lib/kafka/data >/dev/null; then
    echo 'Stop here. Inspect and back up existing KRaft storage before migration. See README.md.' >&2
    exit 1
  fi
fi
echo 'PASS: Kafka binding matches Tailscale and no legacy container storage was detected.'
