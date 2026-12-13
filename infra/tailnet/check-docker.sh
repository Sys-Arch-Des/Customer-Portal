#!/usr/bin/env bash
# Docker resource check for Machines 1-3 (M2-08). Prints one Markdown row for issue #32.
#   infra/tailnet/check-docker.sh m1    # m1 = Dinh (backend), m2 = Tri (backend), m3 = Long (frontend)
# Exit code 0 = pass, 1 = below the minimum, 2 = usage or Docker error. Run it from the repo root.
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
vm_kb=$(docker run --rm busybox:1.37 df -Pk / | awk 'NR==2 {print $4}')
host_kb=$(df -Pk . | awk 'NR==2 {print $4}')
disk_kb=$(( vm_kb < host_kb ? vm_kb : host_kb ))

# Decimal GB: Docker Desktop's "8 GB" setting reports about 7.7 GiB.
mem_gb=$(awk -v b="$mem_bytes" 'BEGIN {printf "%.1f", b / 1e9}')
disk_gb=$(awk -v k="$disk_kb" 'BEGIN {printf "%.1f", k * 1024 / 1e9}')
result=PASS
awk -v m="$mem_gb" -v d="$disk_gb" -v mm="$min_mem_gb" -v md="$min_disk_gb" 'BEGIN {exit !(m >= mm && d >= md)}' || result=FAIL

echo "| Machine | CPUs | Docker RAM | Free Docker disk | Minimum | Compose | Result |"
echo "|---|---:|---:|---:|---|---|---|"
echo "| $machine | $cpus | $mem_gb GB | $disk_gb GB | $min_mem_gb GB RAM, $min_disk_gb GB disk | $compose | $result |"
[ "$result" = PASS ]
