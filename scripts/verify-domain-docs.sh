#!/usr/bin/env bash
# Verify the communications, audit, and analytics runbooks stay tied to versioned contracts.
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"

required_files=(
  "$repo_root/services/communication-service/README.md"
  "$repo_root/services/audit-service/README.md"
  "$repo_root/services/analytics-service/README.md"
  "$repo_root/contracts/audit/catalog.yaml"
  "$repo_root/contracts/kpi/catalog.yaml"
  "$repo_root/contracts/authorization/matrix.yaml"
  "$repo_root/contracts/openapi/v1/openapi.yaml"
  "$repo_root/contracts/privacy/v1/privacy-request.schema.json"
)

for file in "${required_files[@]}"; do
  test -f "$file" || { echo "missing documentation contract: ${file#$repo_root/}" >&2; exit 1; }
done

communication="$repo_root/services/communication-service/README.md"
analytics="$repo_root/services/analytics-service/README.md"
audit="$repo_root/services/audit-service/README.md"

grep -q 'notice.*replay' "$communication"
grep -q 'X-Access-Reason' "$communication"
grep -q 'PENDING.*SENT' "$communication"
grep -q 'contracts/authorization' "$communication"

grep -q 'contracts/kpi/catalog.yaml' "$analytics"
grep -q 'FRESH.*STALE.*NEVER' "$analytics"
grep -q 'institution-scoped' "$analytics"
grep -q 'MFA' "$analytics"

grep -q 'append-only' "$audit"
grep -q 'contracts/audit/catalog.yaml' "$audit"
grep -q 'contracts/privacy/v1' "$audit"
grep -q 'X-Access-Reason' "$audit"
grep -q 'audit correlation' "$audit"

echo "domain documentation and contract references passed"
