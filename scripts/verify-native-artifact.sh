#!/usr/bin/env bash
set -euo pipefail

service="${1:?service name is required}"
artifact="${2:?native artifact path is required}"
test -x "$artifact"
file_output=$(file -b "$artifact")
if [[ "$file_output" != ELF* ]]; then
  echo "native OCI verification requires a Linux ELF executable: $service ($file_output)" >&2
  exit 1
fi
if [[ "$file_output" != *"executable"* || "$file_output" == *"shared library"* || "$file_output" == *"dynamically linked shared library"* ]]; then
  echo "native artifact is not an executable: $service ($file_output)" >&2
  exit 1
fi
echo "native executable verified: $service ($artifact)"
case "$file_output" in
  *"arm64"*) platform=linux/arm64 ;;
  *"x86-64"*|*"x86_64"*) platform=linux/amd64 ;;
  *) echo "unsupported native artifact architecture: $service ($file_output)" >&2; exit 1 ;;
esac

context_dir=$(mktemp -d)
image="native-${service}:verification"
container="native-${service}-verification"
cleanup() {
  docker rm -f "$container" >/dev/null 2>&1 || true
  docker image rm "$image" >/dev/null 2>&1 || true
  rm -rf "$context_dir"
}
trap cleanup EXIT

cp "$artifact" "$context_dir/service"
chmod 0755 "$context_dir/service"
cat >"$context_dir/Dockerfile" <<'DOCKERFILE'
FROM debian:bookworm-slim
COPY service /app/service
RUN useradd --system --uid 10001 app
USER 10001
HEALTHCHECK --interval=1s --timeout=1s --start-period=2s --retries=15 CMD ["/bin/sh", "-c", "kill -0 1"]
ENTRYPOINT ["/app/service"]
DOCKERFILE

docker build --quiet --platform "$platform" --tag "$image" "$context_dir" >/dev/null
docker run --detach --platform "$platform" --name "$container" --env MICRONAUT_SERVER_PORT=0 "$image" >/dev/null
for _ in $(seq 1 30); do
  status=$(docker inspect --format '{{.State.Health.Status}}' "$container" 2>/dev/null || true)
  case "$status" in
    healthy)
      echo "native OCI startup/readiness verified: $service"
      exit 0
      ;;
    unhealthy)
      docker logs "$container" >&2 || true
      echo "native OCI readiness failed: $service" >&2
      exit 1
      ;;
  esac
  sleep 1
done
docker logs "$container" >&2 || true
echo "native OCI readiness timed out: $service" >&2
exit 1
