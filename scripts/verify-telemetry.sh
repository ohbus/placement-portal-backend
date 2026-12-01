#!/usr/bin/env bash
# Internal implementation of `make telemetry`; invoke the Make target for repository workflow.
set -euo pipefail
repo_root="$(cd "$(dirname "$0")/.." && pwd)"
defaults="$repo_root/infra/observability/application-defaults.yml"
fixture="$repo_root/contracts/fixtures/telemetry-smoke.json"
prometheus_url="${PROMETHEUS_URL:-http://localhost:9090}"
loki_url="${LOKI_URL:-http://localhost:3100}"
tempo_url="${TEMPO_URL:-http://localhost:3200}"
for required in prometheus otlp tracecontext baggage kafkaPropagation json queryText pg_stat_statements; do
  rg -q "$required" "$defaults" || { echo "telemetry default missing: $required" >&2; exit 1; }
done
node - "$defaults" <<'NODE'
const fs = require('fs');
const defaults = fs.readFileSync(process.argv[2], 'utf8');
const include = defaults.match(/^  include:\s*\[([^\]]*)\]\s*$/m);
const expected = ['service', 'code', 'errorName', 'category', 'statusClass'];
if (!include) throw new Error('telemetry metrics include list missing');
const labels = include[1].split(',').map((label) => label.trim()).filter(Boolean);
const forbidden = [
  'request', 'request_id', 'response', 'trace', 'trace_id', 'span_id',
  'correlation', 'correlation_id', 'actor', 'actor_id', 'institution',
  'institution_id', 'resource', 'resource_id', 'host', 'message', 'locale',
  'reason'
];
const forbiddenLabels = labels.filter((label) => forbidden.includes(label));
if (forbiddenLabels.length) {
  throw new Error(`forbidden telemetry metric dimensions: ${forbiddenLabels.join(',')}`);
}
if (labels.join(',') !== expected.join(',')) {
  throw new Error(`telemetry metric labels must be exactly ${expected.join(',')}`);
}
NODE
node -e 'const f=JSON.parse(require("fs").readFileSync(process.argv[1], "utf8")); if (!f.synthetic || !f.expected.sameCorrelation || !f.expected.piiFree || f.expected.queryText) process.exit(1)' "$fixture"
if rg -n "(email|phone|aadhaar|apaar|roll[-_ ]?number|document[-_ ]?content|query_text)" "$fixture"; then
  echo "telemetry smoke fixture contains prohibited data" >&2
  exit 1
fi
if [[ "${TELEMETRY_RUNTIME:-false}" == true ]]; then
  curl --fail --silent --show-error --max-time 10 "$prometheus_url/-/ready" >/dev/null
  curl --fail --silent --show-error --max-time 10 "$loki_url/ready" >/dev/null
  curl --fail --silent --show-error --max-time 10 "$tempo_url/ready" >/dev/null
  node - "$prometheus_url/api/v1/query" <<'NODE'
const https = require('https');
const http = require('http');
const endpoint = process.argv[2];
const client = endpoint.startsWith('https:') ? https : http;
client.get(`${endpoint}?query=${encodeURIComponent('up{job="services"} == 1')}`, (response) => {
  let body = '';
  response.on('data', (chunk) => { body += chunk; });
  response.on('end', () => {
    if (response.statusCode !== 200 || !JSON.parse(body).data?.result?.length) process.exit(1);
  });
}).on('error', () => process.exit(1));
NODE
  correlation="${TELEMETRY_SMOKE_CORRELATION_ID:-}"
  if [[ -n "$correlation" ]]; then
    loki_response="$(curl --fail --silent --show-error --max-time 10 --get "$loki_url/loki/api/v1/query" --data-urlencode "query={container=~\".*gateway-service.*\"} |= \"$correlation\"")"
    node -e 'const x=JSON.parse(process.argv[1]); if (!x.data?.result?.length) process.exit(1)' "$loki_response"
    tempo_response="$(curl --fail --silent --show-error --max-time 10 --get "$tempo_url/api/search" --data-urlencode "q=$correlation")"
    node -e 'const x=JSON.parse(process.argv[1]); if (!(x.traces?.length || x.traces?.data?.length)) process.exit(1)' "$tempo_response"
  fi
fi
echo "telemetry smoke contract passed"
