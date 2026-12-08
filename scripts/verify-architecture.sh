#!/usr/bin/env bash
# Internal implementation of `make architecture`; invoke the Make target for repository workflow.
set -euo pipefail
repo_root="$(cd "$(dirname "$0")/.." && pwd)"
services_root="$repo_root/services"

command -v rg >/dev/null || { echo "ripgrep (rg) is required" >&2; exit 1; }

if rg --pcre2 -n "(jakarta\.persistence|javax\.persistence|org\.springframework\.data|io\.micronaut\.data\.(?!connection\.)|@Entity|@Repository|SELECT[[:space:]]+.+[[:space:]]+FROM|INSERT[[:space:]]+INTO|UPDATE[[:space:]]+.+[[:space:]]+SET|DELETE[[:space:]]+FROM)" "$services_root" -g '*.java' -g '*.kt'; then
  echo "service ownership violation: persistence entities, repositories, or SQL must remain local" >&2
  exit 1
fi
if rg -n "project\(\s*['\"]:services:" "$services_root" -g 'build.gradle*'; then
  echo "service ownership violation: services may not depend on another service module" >&2
  exit 1
fi
echo "architecture checks passed"
