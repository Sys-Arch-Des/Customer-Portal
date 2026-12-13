#!/usr/bin/env bash
# Docker resource check for Machines 1-3 (M2-08). Prints a Markdown table for issue #32.
#   infra/tailnet/check-docker.sh m1    # m1 = Dinh (backend), m2 = Tri (backend), m3 = Long (frontend)
# Exit code 0 = pass, 1 = below the minimum, 2 = usage or Docker error. Run it from the repo root.
# Minimums are decimal GB (1 GB = 10^9 bytes); Docker Desktop's "8 GB" setting reports about 8.2 GB.
set -euo pipefail
machine="${1:-}"
case "$machine" in
  m1) min_mem_gb=8; min_disk_gb=30 ;;
  m2) min_mem_gb=4; min_disk_gb=20 ;;
  m3) min_mem_gb=2; min_disk_gb=10 ;;
  *) echo "usage: $0 m1|m2|m3" >&2; exit 2 ;;
esac

if ! docker info >/dev/null 2>&1; then echo "Docker is not running" >&2; exit 2; fi
compose=$(docker compose version --short 2>/dev/null) || { echo "docker compose v2 is missing" >&2; exit 2; }
cpus=$(docker info --format '{{.NCPU}}')
mem_bytes=$(docker info --format '{{.MemTotal}}')
# Free space where Docker stores images and volumes (inside Docker Desktop's VM on macOS and Windows).
# The VM disk can be larger than the host disk behind it, so the check uses the smaller of the two.
docker pull -q busybox:1.37 >/dev/null
unreadable() { echo "Could not read Docker memory or disk space" >&2; exit 2; }
vm_rows=$(docker run --rm busybox:1.37 df -Pk /) || unreadable
vm_kb=$(awk 'NR==2 {print $4}' <<<"$vm_rows")
host_kb=$(df -Pk . | awk 'NR==2 {print $4}') || unreadable
for value in "$mem_bytes" "$vm_kb" "$host_kb"; do
  case "$value" in ''|*[!0-9]*) unreadable ;; esac
done
disk_bytes=$(( (vm_kb < host_kb ? vm_kb : host_kb) * 1024 ))

# Decide on the raw byte counts; round only for display.
result=PASS
if (( mem_bytes < min_mem_gb * 1000000000 || disk_bytes < min_disk_gb * 1000000000 )); then result=FAIL; fi
mem_gb=$(awk -v b="$mem_bytes" 'BEGIN {printf "%.1f", b / 1e9}')
disk_gb=$(awk -v b="$disk_bytes" 'BEGIN {printf "%.1f", b / 1e9}')

echo "| Machine | CPUs | Docker RAM | Free Docker disk | Minimum | Compose | Result |"
echo "|---|---:|---:|---:|---|---|---|"
echo "| $machine | $cpus | $mem_gb GB | $disk_gb GB | $min_mem_gb GB RAM, $min_disk_gb GB disk | $compose | $result |"
[ "$result" = PASS ]
