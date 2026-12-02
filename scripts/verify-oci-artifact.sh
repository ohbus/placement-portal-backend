#!/usr/bin/env bash
set -euo pipefail

image="${1:?image reference is required}"
config="$(docker image inspect "$image" --format '{{json .Config}}')"
node - "$image" "$config" <<'NODE'
const image = process.argv[2];
const config = JSON.parse(process.argv[3]);
if (config.User !== '10001:10001') {
  throw new Error(`${image}: expected non-root user 10001:10001, got ${config.User || '<unset>'}`);
}
if (!Array.isArray(config.Env) || !config.Env.some((value) => value.startsWith('JAVA_TOOL_OPTIONS='))) {
  throw new Error(`${image}: missing controlled JAVA_TOOL_OPTIONS`);
}
console.log(`OCI metadata passed: ${image}`);
NODE
