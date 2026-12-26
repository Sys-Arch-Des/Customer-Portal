#!/usr/bin/env bash
# Run inside the broker after provision.sh (M2-30, M2-35). Creates CP's internal topics and lets only CP use them:
#   rs.cp.payment.events  Payment → Booking, Membership   payment.attempt.succeeded
#   rs.cp.booking.events  Booking → Notification, Rating  booking.status.changed, booking.review.eligibility.changed
#   rs.cp.rating.events   Rating → Booking                review.created, review.archived
#   rs.cp.identity.events Identity → Membership           customer.activated
#   rs.cp.membership.events  Membership → Notification    membership.status.changed
#   rs.cp.payment.checkout.request / .response            Membership, Booking ↔ Payment   payment.checkout.*
# PP gets no grant on these topics, so PP reads and writes are denied. Safe to run again.
set -euo pipefail
cd /opt/kafka/bin
admin=(--bootstrap-server 127.0.0.1:9092 --command-config /dev/shm/admin.properties)
topics=(rs.cp.payment.events rs.cp.booking.events rs.cp.rating.events rs.cp.identity.events
  rs.cp.membership.events rs.cp.payment.checkout.request rs.cp.payment.checkout.response)
for topic in "${topics[@]}"; do
  ./kafka-topics.sh "${admin[@]}" --create --if-not-exists --topic "$topic" --partitions 3 \
    --replication-factor 1 --config retention.ms=259200000 --config retention.bytes=1073741824
  ./kafka-acls.sh "${admin[@]}" --add --allow-principal User:cp --operation Write --operation Read \
    --operation Describe --topic "$topic"
done
for topic in "${topics[@]}"; do
  ./kafka-acls.sh "${admin[@]}" --list --topic "$topic"
done
