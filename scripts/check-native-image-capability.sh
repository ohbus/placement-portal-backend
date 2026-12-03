#!/usr/bin/env bash
set -euo pipefail

# Native-image is capability-gated until service-specific native targets exist.
# Resolve it from JAVA_HOME as well as PATH so the check reflects the selected
# JDK rather than whichever shell happens to be active.
native_image="$(command -v native-image || true)"
if [[ -z "$native_image" && -n "${JAVA_HOME:-}" && -x "$JAVA_HOME/bin/native-image" ]]; then
  native_image="$JAVA_HOME/bin/native-image"
fi
if [[ -z "$native_image" ]]; then
  echo "native-image capability unavailable: native-image executable not found" >&2
  exit 2
fi

"$native_image" --version

repo_root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
# The convention applies the native executable target to every application module;
# fail closed if the convention or any service application is missing.
if ! rg -q 'org\.graalvm\.buildtools:native-gradle-plugin:0\.11\.1' "$repo_root/build-logic/build.gradle.kts" \
  || ! rg -q 'pluginManager\.apply\("org\.graalvm\.buildtools\.native"\)' "$repo_root/build-logic/src/main/kotlin/erp.service-conventions.gradle.kts"; then
  echo "native-image capability unavailable: shared native executable convention is missing" >&2
  exit 2
fi

services=(gateway-service platform-access-service admissions-student-service academics-attendance-service finance-service assessment-result-service communication-service document-service audit-service analytics-service admin-service)
for service in "${services[@]}"; do
  test -s "$repo_root/services/$service/build.gradle.kts" || {
    echo "native-image capability unavailable: service build is missing: $service" >&2
    exit 2
  }
done

echo "native-image capability available with executable targets for ${#services[@]} services"
