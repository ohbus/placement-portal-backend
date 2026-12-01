#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
project="${COMPOSE_PROJECT_NAME:-placement-portal-full-$(date -u +%Y%m%d%H%M%S)-$$}"
compose=(docker compose -p "$project" -f "${COMPOSE_FILE:-$repo_root/compose.yaml}")
export COMPOSE_PROJECT_NAME="$project"
cleanup() {
  "${compose[@]}" --profile app --profile telemetry down --volumes --remove-orphans >/dev/null 2>&1 || true
}
trap cleanup EXIT

build_services="$("${compose[@]}" --profile app --profile telemetry config --format json |
  python3 -c 'import json, sys; print("\n".join(name for name, service in json.load(sys.stdin)["services"].items() if "build" in service))')"
# Serialize builds to avoid concurrent Gradle daemons exhausting Docker memory.
while IFS= read -r service; do
  "${compose[@]}" --profile app --profile telemetry build "$service"
done <<<"$build_services"
"${compose[@]}" --profile app --profile telemetry up -d
make -C "$repo_root" COMPOSE_PROJECT_NAME="$project" stack-health
make -C "$repo_root" package-smoke
GATEWAY_URL="${GATEWAY_URL:-http://localhost:8080}" KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}" \
  bash "$repo_root/scripts/stack-e2e.sh"
correlation_id="$(python3 -c 'import uuid; print(uuid.uuid4())')"
curl --fail --silent --show-error -H "X-Correlation-Id: $correlation_id" \
  "${GATEWAY_URL:-http://localhost:8080}/api/v1/health" >/dev/null
TELEMETRY_RUNTIME=true TELEMETRY_SMOKE_CORRELATION_ID="$correlation_id" \
  bash "$repo_root/scripts/verify-telemetry.sh"
echo "full isolated verification passed: project=$project"
