#!/usr/bin/env bash
# Internal one-shot helper for the Compose kafka-init service, reached through `make infra-up*`.
set -euo pipefail
for topic in \
  topology.institution.v1 topology.campus.v1 topology.department.v1 topology.relationship.v1 \
  identity.membership.v1 identity.role.v1 identity.permission.v1 \
  student.application.v1 student.enrolled.v1 \
  academics.registration.v1 attendance.marked.v1 finance.payment.v1 \
  assessment.result.published.v1 assessment.result.corrected.v1 assessment.transcript.generated.v1 \
  document.scan.completed.v1 communication.notice.delivered.v1 \
  audit.recorded.v1 analytics.kpi.updated.v1 platform.events.v1.dlq; do
  /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --create \
    --if-not-exists --topic "$topic" --partitions 3 --replication-factor 1
done
