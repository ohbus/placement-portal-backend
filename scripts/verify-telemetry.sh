#!/usr/bin/env bash
# Internal implementation of `make telemetry`; invoke the Make target for repository workflow.
set -euo pipefail
repo_root="$(cd "$(dirname "$0")/.." && pwd)"
defaults="$repo_root/infra/observability/application-defaults.yml"
fixture="$repo_root/contracts/fixtures/telemetry-smoke.json"
prometheus_url="${PROMETHEUS_URL:-http://localhost:9090}"
loki_url="${LOKI_URL:-http://localhost:3100}"
tempo_url="${TEMPO_URL:-http://localhost:3200}"
alertmanager_url="${ALERTMANAGER_URL:-http://localhost:9093}"
grafana_url="${GRAFANA_URL:-http://localhost:3000}"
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
rg -q '^  localDays: 7$' "$repo_root/infra/observability/slo-rules.yml"
rg -q 'block_retention: 168h' "$repo_root/infra/observability/tempo/tempo.yml"
rg -q 'retention_period: 168h' "$repo_root/infra/observability/loki/loki.yml"
rg -q 'ServiceDown' "$repo_root/infra/observability/prometheus/alerts.yml"
node "$repo_root/scripts/check-kpi-freshness-alert.js"
node - "$repo_root/infra/observability/grafana/dashboards/foundation.json" <<'NODE'
const fs = require('fs');
const dashboard = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));
if (!Array.isArray(dashboard.panels) || dashboard.panels.length < 3) process.exit(1);
NODE
if [[ "${TELEMETRY_RUNTIME:-false}" == true ]]; then
  check_ready() {
    local name="$1" endpoint="$2"
    for ((attempt = 1; attempt <= 12; attempt++)); do
      if curl --fail --silent --show-error --max-time 10 "$endpoint" >/dev/null; then
        return 0
      fi
      sleep 1
    done
    echo "telemetry readiness failed: $name ($endpoint)" >&2
    return 1
  }
  check_ready prometheus "$prometheus_url/-/ready"
  check_ready loki "$loki_url/ready"
  check_ready tempo "$tempo_url/ready"
  check_ready alertmanager "$alertmanager_url/-/ready"
  check_ready grafana "$grafana_url/api/health"
  node "$repo_root/scripts/check-kpi-freshness-alert.js" "$prometheus_url"
  node - "$prometheus_url/api/v1/rules" "$grafana_url/api/search" <<'NODE'
const http = require('http');
const [rulesEndpoint, dashboardsEndpoint] = process.argv.slice(2);
const get = (endpoint) => new Promise((resolve, reject) => http.get(endpoint, (response) => {
  let body = '';
  response.on('data', (chunk) => { body += chunk; });
  response.on('end', () => resolve([response.statusCode, body]));
}).on('error', reject));
(async () => {
  const [rulesStatus, rulesBody] = await get(rulesEndpoint);
  if (rulesStatus !== 200 || !JSON.parse(rulesBody).data?.groups?.length) process.exit(1);
  const [dashboardStatus, dashboardBody] = await get(dashboardsEndpoint);
  if (dashboardStatus !== 200 || !Array.isArray(JSON.parse(dashboardBody)) || !JSON.parse(dashboardBody).length) process.exit(1);
})().catch(() => process.exit(1));
NODE
  node - "$prometheus_url/api/v1/query" <<'NODE'
const https = require('https');
const http = require('http');
const endpoint = process.argv[2];
const client = endpoint.startsWith('https:') ? https : http;
const query = process.argv[3] || 'up{job="services"} == 1';
client.get(`${endpoint}?query=${encodeURIComponent(query)}`, (response) => {
  let body = '';
  response.on('data', (chunk) => { body += chunk; });
  response.on('end', () => {
    if (response.statusCode !== 200 || !JSON.parse(body).data?.result?.length) process.exit(1);
  });
}).on('error', () => process.exit(1));
NODE
  node - "$prometheus_url/api/v1/query" 'pg_stat_statements_calls_total' <<'NODE'
const https = require('https');
const http = require('http');
const endpoint = process.argv[2];
const query = process.argv[3];
const client = endpoint.startsWith('https:') ? https : http;
client.get(`${endpoint}?query=${encodeURIComponent(query)}`, (response) => {
  let body = '';
  response.on('data', (chunk) => { body += chunk; });
  response.on('end', () => {
    if (response.statusCode !== 200) process.exit(1);
    const results = JSON.parse(body).data?.result;
    if (!results?.length) process.exit(1);
    const forbidden = /^(query|query_text|statement|sql)$/i;
    if (results.some((result) => Object.keys(result.metric || {}).some((label) => forbidden.test(label)))) process.exit(1);
  });
}).on('error', () => process.exit(1));
NODE
  correlation="${TELEMETRY_SMOKE_CORRELATION_ID:-}"
  if [[ -n "$correlation" ]]; then
    loki_found=false
    # Keep ingestion polling bounded while allowing local Alloy/Loki backpressure to settle.
    for ((attempt = 1; attempt <= 300; attempt++)); do
      now_ns="$(date +%s%N)"
      # Cover the full bounded smoke window so slow hosted stacks do not age the event out.
      start_ns="$((now_ns - 600000000000))"
      if loki_response="$(curl --fail --silent --show-error --max-time 10 --get "$loki_url/loki/api/v1/query_range" \
        --data-urlencode "query={container=~\".+\"} |= \"$correlation\"" \
        --data-urlencode "start=$start_ns" --data-urlencode "end=$now_ns" --data-urlencode 'limit=100')" \
        && node -e 'const x=JSON.parse(process.argv[1]); const payload=JSON.stringify(x.data?.result || []); if (!x.data?.result?.length || !payload.includes("gateway-service")) process.exit(1)' "$loki_response"; then
        loki_found=true
        break
      fi
      sleep 1
    done
    if [[ "$loki_found" != true ]]; then
      echo "telemetry smoke failed: Loki has no gateway log for correlation $correlation" >&2
      exit 1
    fi
    tempo_found=false
    tempo_response=""
    # Tempo indexes spans after ingestion; keep the bounded polling window aligned with Loki.
    for ((attempt = 1; attempt <= 300; attempt++)); do
      if tempo_response="$(curl --fail --silent --show-error --max-time 10 --get "$tempo_url/api/search" \
        --data-urlencode "q={.placement.correlation_id = \"$correlation\"}")" \
        && node -e 'const x=JSON.parse(process.argv[1]); const traces=x.traces?.length ? x.traces : (x.traces?.data || []); const payload=JSON.stringify(traces); if (!traces.length || !payload.includes("gateway-service")) process.exit(1)' "$tempo_response"; then
        tempo_found=true
        break
      fi
      sleep 1
    done
    if [[ "$tempo_found" != true ]]; then
      echo "telemetry smoke failed: Tempo has no trace for correlation $correlation" >&2
      exit 1
    fi
    node - "$loki_response" "$tempo_response" <<'NODE'
const forbidden = /(email|phone|aadhaar|apaar|roll[-_ ]?number|document[-_ ]?content|query[_ ]?text|stack[-_ ]?trace|exception[_ ]?class|raw[_ ]?exception|secret|password|credential|bearer\s+[a-z0-9._~-]+)/i;
for (const [name, payload] of [['Loki', process.argv[2]], ['Tempo', process.argv[3]]]) {
  if (forbidden.test(payload)) {
    throw new Error(`${name} telemetry payload contains prohibited data`);
  }
}
NODE
  fi
fi
echo "telemetry smoke contract passed"
