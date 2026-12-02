#!/usr/bin/env bash
set -euo pipefail

project="${COMPOSE_PROJECT_NAME:?COMPOSE_PROJECT_NAME is required}"
compose_file="${COMPOSE_FILE:-compose.yaml}"
compose=(docker compose -p "$project" -f "$compose_file")
services=(
  gateway-service platform-access-service admissions-student-service
  academics-attendance-service finance-service assessment-result-service
  communication-service document-service audit-service analytics-service admin-service
)

for service in "${services[@]}"; do
  container_id="$("${compose[@]}" --profile app ps -q "$service")"
  [[ -n "$container_id" ]] || { echo "docker runtime evidence missing container: $service" >&2; exit 1; }
  inspect="$(docker inspect "$container_id")"
  node - "$service" "$inspect" <<'NODE'
const service = process.argv[2];
const container = JSON.parse(process.argv[3])[0];
const state = container.State || {};
const config = container.Config || {};
const host = container.HostConfig || {};
if (!state.Running || state.Health?.Status !== 'healthy') {
  throw new Error(`${service}: container is not healthy`);
}
if (config.User !== '10001:10001') {
  throw new Error(`${service}: expected non-root runtime user`);
}
if (host.ReadonlyRootfs !== true) {
  throw new Error(`${service}: root filesystem is writable`);
}
if (!host.CapDrop?.includes('ALL')) {
  throw new Error(`${service}: Linux capabilities are not fully dropped`);
}
if (!host.SecurityOpt?.includes('no-new-privileges:true')) {
  throw new Error(`${service}: no-new-privileges is not enabled`);
}
if (!config.Healthcheck?.Test?.length) {
  throw new Error(`${service}: explicit healthcheck is missing`);
}
if (!config.Env?.some((value) => value.startsWith('JAVA_TOOL_OPTIONS='))) {
  throw new Error(`${service}: controlled JAVA_TOOL_OPTIONS is missing`);
}
console.log(`Docker runtime evidence passed: ${service}`);
NODE
done

echo "Docker-only application runtime evidence passed"
