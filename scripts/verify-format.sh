#!/usr/bin/env bash
# Internal implementation of `make format`; invoke the Make target for repository workflow.
set -euo pipefail
repo_root="$(cd "$(dirname "$0")/.." && pwd)"
if rg -n "[[:blank:]]+$" "$repo_root" \
  -g '!**/.gradle/**' -g '!**/build/**' -g '!gradle-wrapper.jar' -g '!*.lock'; then
  echo "trailing whitespace found" >&2
  exit 1
fi
echo "format checks passed"
