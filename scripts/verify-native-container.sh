#!/usr/bin/env bash
set -euo pipefail

image="${1:?image reference is required}"
container="${2:?container name is required}"
cleanup() {
  docker rm --force "$container" >/dev/null 2>&1 || true
}
trap cleanup EXIT

docker run --detach --name "$container" --network none \
  --env MICRONAUT_SERVER_PORT=8080 "$image" >/dev/null
for _ in $(seq 1 20); do
  state="$(docker inspect --format '{{.State.Status}}' "$container" 2>/dev/null || true)"
  health="$(docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{end}}' "$container" 2>/dev/null || true)"
  [[ "$state" == "running" && "$health" == "healthy" ]] && {
    if docker logs "$container" 2>&1 | grep -q 'UnsupportedFeatureError'; then
      echo "native container hit a startup reflection failure: $image" >&2
      exit 1
    fi
    echo "native container healthcheck passed: $image"
    exit 0
  }
  sleep 1
done
docker logs "$container" >&2 || true
echo "native container did not remain running: $image" >&2
exit 1
