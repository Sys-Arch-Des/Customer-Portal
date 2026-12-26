#!/usr/bin/env bash
# M2-52. Exercise the real failure assertions with isolated dependencies.
set -euo pipefail
cd "$(dirname "$0")/../backend"
case "${1:-all}" in
  login|gateway|limit|kafka|rating|reconcile|all) scenario=${1:-all} ;;
  *) echo "Usage: $0 [login|gateway|limit|kafka|rating|reconcile|all]" >&2; exit 2 ;;
esac
docker info >/dev/null
log=$(mktemp)
trap 'rm -f "$log"' EXIT
modules='' tests=''
add_case() {
  [[ "$scenario" == all || "$scenario" == "$1" ]] || return 0
  printf '%-10s %s\n' "$1" "$4"
  case ",$modules," in *",$2,"*) ;; *) modules="${modules:+$modules,}$2" ;; esac
  tests="${tests:+$tests,}$3"
}
add_case login api-gateway 'LoginCircuitBreakerTests#failuresOpenTheCircuitAndThenItFailsFast+afterRecoveryTheProbesCloseTheCircuit' 'Fail Identity, open the circuit, recover through half-open probes.'
add_case gateway api-gateway 'RoutingUnavailableTests#routeWithNoInstanceAnswers503' 'Remove the discovered instance and require HTTP 503.'
add_case limit api-gateway 'ClientRateLimitFilterTests#the101stRequestInAWindowGets429WithRetryAfter' 'Exhaust a client window and require 429 with Retry-After.'
add_case kafka cp-messaging 'MessagingIntegrationTests#resendsWithTheSameCorrelationIdAndBusinessIdUntilPpReplies' 'Delay the partner response and verify IDs survive resends.'
add_case rating rating-service 'RatingApplicationTests#ratingRepliesUseOneShardEvictCachedPagesAndSurviveFailover' 'Stop the partition owner and resume the cursor on the other instance.'
add_case reconcile booking-service 'PaidBookingFlowTests#aLostReplyIsReconciledByLookupAndTheSamePp04NeverRefunds' 'Lose PP-04 reply, reconcile via lookup and verify no extra refund.'
echo "Commit $(git rev-parse --short HEAD)  UTC $(date -u +%FT%TZ)"
if ! mvn -B -pl "$modules" -am test "-Dtest=$tests" -Dsurefire.failIfNoSpecifiedTests=false >"$log" 2>&1; then
  grep -E '^\[ERROR\] (Tests run:|Failed to execute goal|COMPILATION ERROR)' "$log" || true
  echo 'FAIL. Check target/surefire-reports under the failing module.' >&2
  exit 1
fi
# -am permits dependency modules without matching tests. Require each named method in this run.
python3 - "$tests" "$log" <<'PY'
import sys, pathlib, xml.etree.ElementTree as ET
log=pathlib.Path(sys.argv[2]).read_text(errors='replace')
for selector in sys.argv[1].split(','):
    cls,methods=selector.split('#')
    reports=list(pathlib.Path('.').glob('*/target/surefire-reports/TEST-*.'+cls+'.xml'))
    if len(reports)!=1 or 'Running '+reports[0].stem[5:] not in log:
        sys.exit('Missing current run for '+cls)
    cases={c.get('name'):c for c in ET.parse(reports[0]).findall('testcase')}
    for method in methods.split('+'):
        test=cases.get(method)
        if test is None or any(test.find(x) is not None for x in ('skipped','failure','error')):
            sys.exit('No passing result for '+method)
        print('PASS',method)
PY
