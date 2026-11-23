#!/usr/bin/env bash
# Compatibility shim. The canonical full repository gate is `make check`.
set -euo pipefail
repo_root="$(cd "$(dirname "$0")/.." && pwd)"
exec make -C "$repo_root" check
