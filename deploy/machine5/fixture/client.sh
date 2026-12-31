#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
[[ $(pwd -P) == /opt/machine5-fixture ]]
case "${1:-}" in
    publish) client=fixture-pp ;;
    probe) client=platform-14 ;;
    *) exit 2 ;;
esac
grep -Fxq 'bootstrap.servers=machine5:9095' "runtime/$client.properties"
docker run --rm --pull never --read-only --user 0:0 --cap-drop ALL --security-opt no-new-privileges \
  --network machine5-fixture_default \
  --mount "type=bind,src=$PWD/runtime/$client.properties,dst=/run/secrets/client,readonly" \
  --mount "type=bind,src=$PWD/runtime/broker/ca.crt,dst=/run/secrets/machine5_ca,readonly" \
  --mount "type=bind,src=$PWD/fixture/provider.py,dst=/app/provider.py,readonly" \
  roomscanner-pms:fixture-9095 python provider.py "$1"
