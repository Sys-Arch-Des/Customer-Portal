#!/usr/bin/env bash
# Reproduce the boot race in fresh network namespaces without changing the host.
set -euo pipefail
cd "$(dirname "$0")"
setting=$(grep '^net.ipv4.ip_nonlocal_bind=' sysctl.d/90-machine4-kafka.conf)
for value in net.ipv4.ip_nonlocal_bind=0 "$setting"; do
  docker run --rm -i --network none --sysctl "$value" python:3.12-slim python - "${value#*=}" <<'PY'
import errno, socket, sys

with socket.socket() as listener:
    try:
        listener.bind(("100.80.0.1", 9094))
    except OSError as error:
        if error.errno != errno.EADDRNOTAVAIL or sys.argv[1] != "0":
            raise
    else:
        assert sys.argv[1] == "1"
PY
done
[[ $setting == net.ipv4.ip_nonlocal_bind=1 ]]
echo 'PASS: port 9094 binds to the absent address only with the Machine 4 setting'
