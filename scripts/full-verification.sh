#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
project="${COMPOSE_PROJECT_NAME:-placement-portal-full-$(date -u +%Y%m%d%H%M%S)-$$}"
compose=(docker compose -p "$project" -f "${COMPOSE_FILE:-$repo_root/compose.yaml}")
profile_args=(--profile app)
case "${FULL_TELEMETRY:-true}" in
  true) profile_args+=(--profile telemetry) ;;
  false) ;;
  *) echo "FULL_TELEMETRY must be true or false" >&2; exit 2 ;;
esac
export COMPOSE_PROJECT_NAME="$project"
cleanup() {
  "${compose[@]}" "${profile_args[@]}" down --volumes --remove-orphans >/dev/null 2>&1 || true
}
trap cleanup EXIT

build_services="$("${compose[@]}" "${profile_args[@]}" config --format json |
  python3 -c 'import json, sys; print("\n".join(name for name, service in json.load(sys.stdin)["services"].items() if "build" in service))')"
# Serialize builds to avoid concurrent Gradle daemons exhausting Docker memory.
while IFS= read -r service; do
  "${compose[@]}" "${profile_args[@]}" build "$service"
done <<<"$build_services"
"${compose[@]}" "${profile_args[@]}" up -d
make -C "$repo_root" COMPOSE_PROJECT_NAME="$project" infra-health
make -C "$repo_root" COMPOSE_PROJECT_NAME="$project" stack-health
# Application startup and readiness are exercised only inside the Compose project.
make -C "$repo_root" COMPOSE_PROJECT_NAME="$project" docker-runtime-evidence
COMPOSE_PROJECT_NAME="$project" COMPOSE_FILE="${COMPOSE_FILE:-$repo_root/compose.yaml}" \
  bash "$repo_root/scripts/verify-docker-package.sh"
migration_services="$("${compose[@]}" "${profile_args[@]}" config --format json |
  python3 -c 'import json, sys; print("\n".join(name for name in json.load(sys.stdin)["services"] if name.endswith("-migration")))')"
while IFS= read -r service; do
  [[ -n "$service" ]] || continue
  row="$("${compose[@]}" "${profile_args[@]}" ps --all --format '{{.Service}}|{{.State}}|{{.Health}}|{{.ExitCode}}' "$service")"
  [[ "$row" == "$service|exited||0" ]] || {
    printf 'migration verification failed: %s\n%s\n' "$service" "$row" >&2
    exit 1
  }
done <<<"$migration_services"
COMPOSE_PROJECT_NAME="$project" COMPOSE_FILE="${COMPOSE_FILE:-$repo_root/compose.yaml}" \
  bash "$repo_root/scripts/verify-migration-boundaries.sh"
# Docker package smoke above verifies the packaged runtime and checksums from inside
# each image; keep the host Gradle artifact/SBOM gate as a separate make target.
correlation_id="$(python3 -c 'import uuid; print(uuid.uuid4())')"
GATEWAY_URL="${GATEWAY_URL:-http://localhost:8080}" KEYCLOAK_URL="${KEYCLOAK_URL:-http://localhost:8180}" \
  TELEMETRY_SMOKE_CORRELATION_ID="$correlation_id" \
  bash "$repo_root/scripts/stack-e2e.sh"
if [[ "${FULL_TELEMETRY:-true}" == true ]]; then
  TELEMETRY_RUNTIME=true TELEMETRY_SMOKE_CORRELATION_ID="$correlation_id" \
    bash "$repo_root/scripts/verify-telemetry.sh"
fi
echo "full isolated verification passed: project=$project"
