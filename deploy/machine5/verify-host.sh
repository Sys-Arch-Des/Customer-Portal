#!/usr/bin/env bash
# Verify the deployed infrastructure without touching application data or live offsets.
set -euo pipefail
cd "$(dirname "$0")"
docker compose exec -T postgres sh -ec '
  export PGPASSWORD=$(cat /run/secrets/db_app)
  exec psql -X -v ON_ERROR_STOP=1 -h 127.0.0.1 -U pms_app -d pms -At
' <<'SQL' | grep -Fx '6|2|f|f'
SELECT (SELECT count(*) FROM pg_tables WHERE schemaname='public'
    AND tablename IN ('platform_registry','partner_grant','catalog_listing',
                      'order_route','hop_correlation','dedup_record')),
       count(*) FILTER (WHERE (code,role) IN (('platform-14','CP'),('pms','PMS'))),
       has_table_privilege('partner_grant', 'INSERT'),
       has_table_privilege('order_route', 'UPDATE')
FROM platform_registry WHERE active;
SQL
echo 'PMS database schema and application permissions OK'
for principal in pms platform-14; do
  topics=$(sed 's|/run/secrets/machine5_ca|/run/broker/ca.crt|' "runtime/$principal.properties" |
    docker compose exec -T kafka bash -ec '
      umask 077
      conf=$(mktemp /dev/shm/verify.XXXXXX)
      trap "rm -f $conf" EXIT
      cat > "$conf"
      /opt/kafka/bin/kafka-topics.sh --bootstrap-server machine5:9094 \
        --command-config "$conf" --list
    ')
  for topic in rs.pms.{in,out}.platform-14.{events,request,response}; do
    grep -Fxq "$topic" <<< "$topics" || { echo "Missing $topic for $principal" >&2; exit 1; }
  done
  # The router can see multiple platforms. CP must still be isolated to its own topics.
  if [[ $principal == platform-14 ]] && [[ $(grep -c '^rs\.pms\.' <<< "$topics") != 6 ]]; then
    echo "Unexpected PMS topic access for $principal" >&2
    exit 1
  fi
  echo "$principal TLS/SCRAM and six topics OK"
done
