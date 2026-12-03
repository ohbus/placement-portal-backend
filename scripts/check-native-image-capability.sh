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

# A toolchain alone is not a deliverable. Require a checked-in service target
# before CI or local packaging can claim native coverage.
if ! rg -l --glob 'services/**/build.gradle.kts' --glob 'services/**/build.gradle' \
  'nativeCompile|nativeImage|org\.graalvm\.buildtools\.native' services >/dev/null 2>&1; then
  echo "native-image capability unavailable: no service-specific native build target is configured" >&2
  exit 2
fi

echo "native-image capability available with a configured service target"
