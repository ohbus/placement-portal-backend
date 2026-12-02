// Internal check for make telemetry. Uses only synthetic rule fixtures.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const root = path.resolve(__dirname, '..');
const rules = fs.readFileSync(path.join(root, 'infra/observability/prometheus/alerts.yml'), 'utf8');
const block = rules.match(/      - alert: AnalyticsKpiStale\n([\s\S]*?)(?=      - alert:|  - name:|$)/)?.[1];
assert.ok(block, 'AnalyticsKpiStale rule is missing');
const expression = block.match(/        expr: >-\n([\s\S]*?)        labels:/)?.[1].trim();
const normalize = (value) => value.replace(/\s+/g, '');
const counter = 'analytics_kpi_queries_total{freshness=~"STALE|NEVER"}';
const expected = `sum by (kpi) ((increase(${counter}[5m]) > 0) or (${counter} unless ${counter} offset 5m)) > 0`;
assert.equal(normalize(expression || ''), normalize(expected), 'KPI freshness rule expression changed; update its evidence');
assert.equal(block.match(/        labels:\n([\s\S]*?)        annotations:/)?.[1], '          severity: warning\n', 'KPI alert labels must stay bounded');
assert.match(block, /summary: Analytics KPI query returned non-current data/);
assert.match(block, /description: A KPI query reported STALE or NEVER within the last five minutes\. Unqueried projections are not monitored by this signal\./);
const fixtures = fs.readFileSync(path.join(root, 'infra/observability/prometheus/alerts.test.yml'), 'utf8');
for (const name of ['stale traffic alerts and expires without retaining identifying labels',
  'first stale query creates a nonzero counter', 'never projected KPI query alerts',
  'fresh queries and unused stale counter never alert']) {
  assert.ok(fixtures.includes(`name: ${name}\n`), `missing KPI alert fixture: ${name}`);
}

async function checkRuntime(endpoint) {
  const response = await fetch(`${endpoint.replace(/\/$/, '')}/api/v1/rules`, {signal: AbortSignal.timeout(10000)});
  assert.equal(response.status, 200, 'Prometheus rules API failed');
  const payload = await response.json();
  assert.equal(payload.status, 'success');
  const alerts = payload.data?.groups?.flatMap((group) => group.rules || [])
    .filter((rule) => rule.name === 'AnalyticsKpiStale');
  assert.equal(alerts?.length, 1, 'Prometheus must load exactly one KPI freshness alert');
  const alert = alerts[0];
  assert.equal(normalize(alert.query), normalize(expected), 'loaded KPI freshness expression differs');
  assert.equal(alert.health, 'ok', 'KPI freshness rule evaluation is unhealthy');
  assert.ok(!alert.lastError, 'KPI freshness rule evaluation failed');
  assert.deepEqual(alert.labels, {severity: 'warning'});
  assert.ok(!alert.duration, 'KPI freshness alert must signal the first observed non-current query');
}
if (process.argv[2]) checkRuntime(process.argv[2]).catch((error) => {console.error(error.message); process.exitCode = 1;});
