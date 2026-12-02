#!/usr/bin/env bash
set -euo pipefail

project="${COMPOSE_PROJECT_NAME:?COMPOSE_PROJECT_NAME is required}"
compose_file="${COMPOSE_FILE:-compose.yaml}"
compose=(docker compose -p "$project" -f "$compose_file")

services="$(${compose[@]} --profile app --profile telemetry config --format json | python3 -c 'import json,sys; print("\n".join(name for name, service in json.load(sys.stdin)["services"].items() if "build" in service))')"
while IFS= read -r service; do
  [[ -n "$service" ]] || continue
  image="$(${compose[@]} --profile app --profile telemetry images -q "$service")"
  [[ -n "$image" ]] || { echo "Docker package evidence missing image: $service" >&2; exit 1; }
  if [[ "$service" == *-migration ]]; then
    docker run --rm --entrypoint /bin/sh "$image" -c 'test -s /app/migration-runner.jar'
  else
    docker run --rm --entrypoint /bin/sh "$image" -c "test -x /app/bin/$service"
  fi
  echo "Docker package evidence passed: $service"
done <<<"$services"

echo "Docker-only packaged runtime evidence passed"
