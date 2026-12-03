#!/usr/bin/env bash
set -euo pipefail

image="${1:?image reference is required}"
service="${2:-}"
config="$(docker image inspect "$image" --format '{{json .Config}}')"
node - "$image" "$service" "$config" <<'NODE'
const image = process.argv[2];
const service = process.argv[3];
const config = JSON.parse(process.argv[4]);
if (config.User !== '10001:10001') {
  throw new Error(`${image}: expected non-root user 10001:10001, got ${config.User || '<unset>'}`);
}
if (!Array.isArray(config.Env) || !config.Env.some((value) => value.startsWith('JAVA_TOOL_OPTIONS='))) {
  throw new Error(`${image}: missing controlled JAVA_TOOL_OPTIONS`);
}
if (!service) {
  throw new Error(`${image}: service name is required for packaged startup checks`);
}
const entrypoint = Array.isArray(config.Entrypoint) ? config.Entrypoint.join(' ') : '';
if (service.endsWith('-migration')) {
  if (!entrypoint.includes('MigrationRunner')) {
    throw new Error(`${image}: migration entrypoint must invoke MigrationRunner`);
  }
} else {
  if (!entrypoint.includes(`/app/bin/$SERVICE`)) {
    throw new Error(`${image}: service entrypoint must invoke /app/bin/$SERVICE`);
  }
  if (!config.Healthcheck || !Array.isArray(config.Healthcheck.Test) || config.Healthcheck.Test[0] !== 'CMD-SHELL') {
    throw new Error(`${image}: application image is missing a shell healthcheck`);
  }
}
console.log(`OCI metadata passed: ${image}`);
NODE

if [[ "$service" != *-migration ]]; then
  docker run --rm --entrypoint /bin/sh "$image" -c "test -x /app/bin/$service"
fi
echo "OCI packaged startup checks passed: $image"
