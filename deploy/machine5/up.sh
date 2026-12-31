#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
[[ -f runtime/ready ]] || { echo 'Initialize or restore Machine 5 first.' >&2; exit 1; }
# Refuse to proxy a test broker from an operator laptop or an untagged VM.
tailscale status --json | python3 -c '
import json, sys
s = json.load(sys.stdin)
node = s["Self"]
if (s["BackendState"] != "Running" or not node.get("Online")
        or node["DNSName"].split(".")[0] != "machine5"
        or "tag:machine5" not in (node.get("Tags") or [])):
    sys.exit("Expected an online machine5 node with tag:machine5")
'
bash private.sh
tailscale serve --bg --tcp=9094 tcp://127.0.0.1:19094
tailscale serve status
