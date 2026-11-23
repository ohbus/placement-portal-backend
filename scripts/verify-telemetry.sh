#!/usr/bin/env bash
# Internal implementation of `make telemetry`; invoke the Make target for repository workflow.
set -euo pipefail
repo_root="$(cd "$(dirname "$0")/.." && pwd)"
defaults="$repo_root/infra/observability/application-defaults.yml"
fixture="$repo_root/contracts/fixtures/telemetry-smoke.json"
for required in prometheus otlp tracecontext baggage kafkaPropagation json queryText pg_stat_statements; do
  rg -q "$required" "$defaults" || { echo "telemetry default missing: $required" >&2; exit 1; }
done
node -e 'const f=JSON.parse(require("fs").readFileSync(process.argv[1], "utf8")); if (!f.synthetic || !f.expected.sameCorrelation || !f.expected.piiFree || f.expected.queryText) process.exit(1)' "$fixture"
if rg -n "(email|phone|aadhaar|apaar|roll[-_ ]?number|document[-_ ]?content|query_text)" "$fixture"; then
  echo "telemetry smoke fixture contains prohibited data" >&2
  exit 1
fi
echo "telemetry smoke contract passed"
