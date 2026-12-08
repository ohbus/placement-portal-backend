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
    docker run --rm --entrypoint /bin/sh "$image" -c '
      set -eu
      jar=$(find /app/migration-lib -maxdepth 1 -type f -name "migration-runner*.jar" -print -quit)
      test -n "$jar"
      test -s "$jar"
      lib_jar=$(find /app/lib -maxdepth 1 -type f -name "*.jar" -print -quit)
      test -n "$lib_jar"
      test -s "$lib_jar"
      sha256sum /app/migration-lib/*.jar | awk "match(\$1, /^[a-f0-9]{64}$/) { found=1 } !match(\$1, /^[a-f0-9]{64}$/) { bad=1 } END { exit((found && !bad) ? 0 : 1) }"
    '
  else
    docker run --rm --entrypoint /bin/sh "$image" -c "
      set -eu
      test -x /app/bin/$service
      jar=\$(find /app/lib -maxdepth 1 -type f -name '*.jar' -print -quit)
      test -n \"\$jar\"
      test -s \"\$jar\"
      sha256sum /app/lib/*.jar | awk 'match(\$1, /^[a-f0-9]{64}$/) { found=1 } END { exit(found ? 0 : 1) }'
    "
  fi
  echo "Docker package evidence passed: $service"
done <<<"$services"

echo "Docker-only packaged runtime evidence passed"
