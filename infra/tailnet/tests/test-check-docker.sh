#!/usr/bin/env bash
# Boundary and error tests for check-docker.sh with stub docker and df commands (M2-08). No Docker needed.
#   infra/tailnet/tests/test-check-docker.sh
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
script="$here/../check-docker.sh"
bin=$(mktemp -d); trap 'rm -rf "$bin"' EXIT
cat > "$bin/docker" <<'STUB'
#!/bin/sh
case "$1" in
  info) case "${3:-}" in *NCPU*) echo 4 ;; *MemTotal*) echo "$FIXTURE_MEM" ;; esac ;;
  compose) echo 2.40.3 ;;
  pull) ;;
  run) echo 'Filesystem 1024-blocks Used Available Capacity Mounted on'
       [ -n "$FIXTURE_VM_KB" ] && echo "overlay 100 1 $FIXTURE_VM_KB 1% /"
       exit "${FIXTURE_DF_EXIT:-0}" ;;
esac
STUB
cat > "$bin/df" <<'STUB'
#!/bin/sh
echo 'Filesystem 1024-blocks Used Available Capacity Mounted on'
echo "/dev/disk 100 1 $FIXTURE_HOST_KB 1% /"
STUB
chmod +x "$bin/docker" "$bin/df"

failures=0
check() {  # name expected-exit machine mem-bytes vm-kib host-kib [df-exit]
  local out rc
  out=$(PATH="$bin:$PATH" FIXTURE_MEM="$4" FIXTURE_VM_KB="$5" FIXTURE_HOST_KB="$6" FIXTURE_DF_EXIT="${7:-0}" \
        bash "$script" "$3" 2>&1); rc=$?
  if [ "$rc" = "$2" ]; then echo "ok   $1 (exit $rc)"; else echo "FAIL $1: expected exit $2, got $rc"; echo "$out"; failures=$((failures + 1)); fi
}
big=999999999
check 'm2 memory exactly 4 GB passes'            0 m2 4000000000 "$big" "$big"
check 'm2 memory 1 byte under 4 GB fails'         1 m2 3999999999 "$big" "$big"
check 'm2 memory 3.95 GB (shows 4.0) fails'       1 m2 3951845376 "$big" "$big"
check 'm2 disk exactly 20 GB passes'              0 m2 8000000000 19531250 "$big"
check 'm2 disk 1 KiB under 20 GB fails'           1 m2 8000000000 19531249 "$big"
check 'host disk under 20 GB fails'               1 m2 8000000000 "$big" 19531249
check 'm1 at both minimums passes'                0 m1 8000000000 29296875 "$big"
check 'm3 memory 1 byte under 2 GB fails'         1 m3 1999999999 "$big" "$big"
check 'df in Docker fails'                        2 m3 8000000000 "$big" "$big" 1
check 'df in Docker prints no row'                2 m3 8000000000 '' "$big"
check 'unknown machine'                           2 m9 8000000000 "$big" "$big"
[ "$failures" -eq 0 ] && echo "all check-docker.sh tests passed" || { echo "$failures failed"; exit 1; }
