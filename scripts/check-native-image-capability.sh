#!/usr/bin/env bash
set -euo pipefail

# Native-image is capability-gated until a service-specific native target exists.
if ! command -v native-image >/dev/null 2>&1; then
  echo "native-image capability unavailable: no native build target is configured" >&2
  exit 2
fi

native-image --version
echo "native-image capability available; service native targets remain required"
