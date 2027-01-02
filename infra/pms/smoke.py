"""Read-only Joint smoke check. Run on a Docker host with access to the CP containers."""
import argparse
import json
import re
import subprocess
import sys
from datetime import date, datetime, timedelta, timezone
from urllib.parse import urlencode

PROVIDERS = ("platform-sq1-pp", "platform-sq5-pp")
FILES = ("/run/pms/platform-14.properties", "/run/pms/ca.crt")
CHECK_CLIENT = r'''
set -eu
test -s /run/pms/ca.crt && test -r /run/pms/ca.crt || exit 1
case " $JAVA_TOOL_OPTIONS " in
  *" -Dcp.pms.client-file=/run/pms/platform-14.properties "*) ;;
  *) exit 1 ;;
esac
awk -F '[[:space:]]*=[[:space:]]*' '
  { sub(/\r$/, ""); sub(/^[[:space:]]+/, "") }
  $1 == "bootstrap.servers" { broker = $2 }
  $1 == "security.protocol" { protocol = $2 }
  $1 == "sasl.mechanism" { mechanism = $2 }
  $1 == "ssl.truststore.location" { ca = $2 }
  END { exit !(broker == "machine5:9096" && protocol == "SASL_SSL" &&
               mechanism == "SCRAM-SHA-512" && (ca == "ca.crt" || ca == "/run/pms/ca.crt")) }
' /run/pms/platform-14.properties
'''


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def docker(*args):
    return subprocess.run(["docker", *args], capture_output=True, text=True,
                          timeout=30, check=True).stdout


def bundle(container):
    mounts = json.loads(docker("inspect", "--format", "{{json .Mounts}}", container))
    sources = {m["Destination"]: m["Source"] for m in mounts
               if m["Type"] == "bind" and m["RW"] is False}
    require(all(path in sources for path in FILES), "missing read-only client or CA mount")
    docker("exec", container, "sh", "-ec", CHECK_CLIENT)
    return tuple(sources[path] for path in FILES)


def get(container, port, path):
    return json.loads(docker("exec", container, "curl", "-fsS", "--max-time", "22",
                             f"http://127.0.0.1:{port}{path}"))


def run(args):
    for name in (args.search, args.booking, args.room):
        require(re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9_.-]*", name), "invalid container or room ID")
    today = datetime.now(timezone(timedelta(hours=7))).date()
    require(args.check_in >= today and 1 <= (args.check_out - args.check_in).days <= 30,
            "choose 1–30 nights starting today or later in property time")
    require(bundle(args.search) == bundle(args.booking), "client bundles differ")
    print("PASS Joint mounts and client settings on both services")
    for name, port in ((args.search, 8002), (args.booking, 8005)):
        require(get(name, port, "/actuator/health")["status"] == "UP", f"port {port} unhealthy")
    info = get(args.booking, 8005, "/actuator/info").get("pmsBooking", {})
    require(info.get("group") == "platform-14.booking" and info.get("assigned") is True,
            "no recent platform-14.booking partition assignment on this replica")
    print("PASS service health and recent Booking consumer assignment")
    query = urlencode(dict(platformId=args.platform, checkIn=args.check_in,
                           checkOut=args.check_out, adults=2, children=0, rooms=1))
    room = get(args.search, 8002, f"/api/v1/rooms/{args.room}?{query}")["data"]
    require(room["room"] == {"platformId": args.platform, "entityId": args.room},
            "unexpected provider or room")
    price = room["priceHintPerNight"]
    require(price["currency"] == "USD" and price["amount"] > 0, "expected a positive USD rate")
    require(room["capacity"] >= 2 and room["availableQuantity"] >= 1, "insufficient availability")
    print(f"PASS HTTP-17 {args.platform} {args.room} {args.check_in} to {args.check_out} USD")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("search", "booking", "room"):
        parser.add_argument("--" + key, required=True)
    parser.add_argument("--platform", choices=PROVIDERS, required=True)
    parser.add_argument("--check-in", type=date.fromisoformat, required=True)
    parser.add_argument("--check-out", type=date.fromisoformat, required=True)
    try:
        run(parser.parse_args())
    except (OSError, subprocess.SubprocessError, json.JSONDecodeError, KeyError, TypeError, AttributeError):
        sys.exit("FAIL check Docker access, Joint settings and the last service response")
    except ValueError as exc:
        sys.exit(f"FAIL {exc}")


if __name__ == "__main__":
    main()
