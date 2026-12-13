#!/usr/bin/env bash
# Exercise deployment decisions without touching a running broker.
set -euo pipefail
cd "$(dirname "$0")"
sysctl() { echo "${EARLY_BIND:-1}"; }
tailscale() { echo "${IP:-100.80.0.1}"; }
docker() {
  case "$1 $2" in
    'compose config') printf '{"services":{"kafka":{"ports":[{"host_ip":"%s","target":9094,"published":"9094"}]}}}\n' "${BIND:-100.80.0.1}" ;;
    'compose ps') echo existing ;;
    'exec existing') [[ ${LEGACY:-no} == no ]] ;;
    'inspect --format') echo "${MOUNT:-/var/lib/kafka/data}" ;;
    *) return 2 ;;
  esac
}
export -f sysctl tailscale docker
bash preflight.sh
for setting in EARLY_BIND=0 IP=192.168.1.1 BIND=0.0.0.0 LEGACY=yes MOUNT=/tmp; do
  if env "$setting" bash preflight.sh; then
    echo "Preflight unexpectedly accepted $setting" >&2
    exit 1
  fi
done
echo 'PASS: preflight rejected missing boot setting, wrong IP, public binding, legacy storage and missing mount'
