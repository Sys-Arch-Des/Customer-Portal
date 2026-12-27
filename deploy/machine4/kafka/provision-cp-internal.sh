#!/usr/bin/env bash
# Run inside the broker after provision.sh (M2-30, M2-35). Creates CP's internal topics and lets only CP use them:
#   rs.cp.payment.events  Payment → Booking, Membership   payment.attempt.succeeded
#   rs.cp.booking.events  Booking → Notification, Rating  booking.status.changed, booking.review.eligibility.changed
#   rs.cp.rating.events   Rating → Booking                review.created, review.archived
#   rs.cp.identity.events Identity → Membership           customer.activated
#   rs.cp.membership.events  Membership → Notification    membership.status.changed
#   rs.cp.payment.checkout.request / .response            Membership, Booking ↔ Payment   payment.checkout.*
set -euo pipefail
cd /opt/kafka/bin
admin=(--bootstrap-server 127.0.0.1:9092 --command-config /dev/shm/admin.properties)
topics=(rs.cp.{payment,booking,rating,identity,membership}.events)
for operation in identity.contact booking.quote booking.order booking.binding payment.checkout payment.refund; do
  topics+=("rs.cp.$operation.request" "rs.cp.$operation.response")
done

# One ACL call for all literal resources. No prefix grant on rs.cp.*.
args=()
for topic in "${topics[@]}"; do
  ./kafka-topics.sh "${admin[@]}" --create --if-not-exists --topic "$topic" --partitions 3 \
    --replication-factor 1 --config retention.ms=259200000 --config retention.bytes=1073741824
  # --if-not-exists leaves old settings untouched. Apply to exactly these CP-only pairs on upgrades too.
  if [[ $topic == *.request || $topic == *.response ]]; then
    ./kafka-configs.sh "${admin[@]}" --entity-type topics --entity-name "$topic" --alter \
      --add-config retention.ms=900000,segment.ms=300000
  fi
  args+=(--topic "$topic")
done
./kafka-acls.sh "${admin[@]}" --add --allow-principal User:cp --operation Write --operation Read \
  --operation Describe "${args[@]}"
./kafka-acls.sh "${admin[@]}" --list "${args[@]}" --resource-pattern-type match
