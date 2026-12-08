"""Telemetry contract and runtime smoke verification."""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any

from portal_tools.checks._common import default_repo_root, load_json_strict

REQUIRED_DEFAULTS = (
    "prometheus",
    "otlp",
    "tracecontext",
    "baggage",
    "kafkaPropagation",
    "json",
    "queryText",
    "pg_stat_statements",
)

EXPECTED_METRIC_LABELS = ["service", "code", "errorName", "category", "statusClass"]

FORBIDDEN_METRIC_LABELS = frozenset(
    {
        "request",
        "request_id",
        "response",
        "trace",
        "trace_id",
        "span_id",
        "correlation",
        "correlation_id",
        "actor",
        "actor_id",
        "institution",
        "institution_id",
        "resource",
        "resource_id",
        "host",
        "message",
        "locale",
        "reason",
    }
)

FIXTURE_PROHIBITED_RE = re.compile(
    r"(email|phone|aadhaar|apaar|roll[-_ ]?number|document[-_ ]?content|query[-_ ]?text)"
)

RUNTIME_PROHIBITED_RE = re.compile(
    r"(email|phone|aadhaar|apaar|roll[-_ ]?number|document[-_ ]?content|query[_ ]?text"
    r"|stack[-_ ]?trace|exception[_ ]?class|raw[_ ]?exception|secret|password|credential"
    r"|bearer\s+[a-z0-9._~-]+)",
    re.IGNORECASE,
)

PG_STAT_FORBIDDEN_LABEL_RE = re.compile(r"^(query|query_text|statement|sql)$", re.IGNORECASE)

KPI_COUNTER = 'analytics_kpi_queries_total{freshness=~"STALE|NEVER"}'
EXPECTED_KPI_EXPRESSION = (
    f"sum by (kpi) ((increase({KPI_COUNTER}[5m]) > 0) "
    f"or ({KPI_COUNTER} unless {KPI_COUNTER} offset 5m)) > 0"
)
EXPECTED_KPI_FIXTURES = (
    "stale traffic alerts and expires without retaining identifying labels",
    "first stale query creates a nonzero counter",
    "never projected KPI query alerts",
    "fresh queries and unused stale counter never alert",
)


def _normalize_expr(value: str) -> str:
    return re.sub(r"\s+", "", value)


def _read_text_strict(path: Path) -> str:
    if not path.is_file():
        raise SystemExit(f"missing telemetry artifact: {path}")
    return path.read_text(encoding="utf-8")


def validate_kpi_freshness_static(repo_root: Path) -> None:
    """Validate static Prometheus KPI freshness alert rules and test fixtures."""
    alerts_path = repo_root / "infra/observability/prometheus/alerts.yml"
    fixtures_path = repo_root / "infra/observability/prometheus/alerts.test.yml"
    rules_text = _read_text_strict(alerts_path)
    block_match = re.search(
        r"      - alert: AnalyticsKpiStale\n([\s\S]*?)(?=      - alert:|  - name:|$)",
        rules_text,
    )
    if not block_match:
        raise SystemExit("AnalyticsKpiStale rule is missing")
    block = block_match.group(1)

    expr_match = re.search(r"        expr: >-\n([\s\S]*?)        labels:", block)
    expression = expr_match.group(1).strip() if expr_match else ""
    if _normalize_expr(expression) != _normalize_expr(EXPECTED_KPI_EXPRESSION):
        raise SystemExit("KPI freshness rule expression changed; update its evidence")

    labels_match = re.search(r"        labels:\n([\s\S]*?)        annotations:", block)
    if not labels_match or labels_match.group(1) != "          severity: warning\n":
        raise SystemExit("KPI alert labels must stay bounded")

    if not re.search(r"summary: Analytics KPI query returned non-current data", block):
        raise SystemExit("KPI alert summary annotation is missing or changed")
    if not re.search(
        r"description: A KPI query reported STALE or NEVER within the last five minutes\. "
        r"Unqueried projections are not monitored by this signal\.",
        block,
    ):
        raise SystemExit("KPI alert description annotation is missing or changed")

    fixtures_text = _read_text_strict(fixtures_path)
    for name in EXPECTED_KPI_FIXTURES:
        if f"name: {name}\n" not in fixtures_text:
            raise SystemExit(f"missing KPI alert fixture: {name}")


def validate_static(repo_root: Path) -> None:
    """Validate static telemetry defaults, fixtures, retention, alerts, and dashboards."""
    defaults_path = repo_root / "infra/observability/application-defaults.yml"
    fixture_path = repo_root / "contracts/fixtures/telemetry-smoke.json"

    defaults_text = _read_text_strict(defaults_path)
    for required in REQUIRED_DEFAULTS:
        if required not in defaults_text:
            raise SystemExit(f"telemetry default missing: {required}")

    include_match = re.search(r"^  include:\s*\[([^\]]*)\]\s*$", defaults_text, re.MULTILINE)
    if not include_match:
        raise SystemExit("telemetry metrics include list missing")
    labels = [label.strip() for label in include_match.group(1).split(",") if label.strip()]
    forbidden_labels = [label for label in labels if label in FORBIDDEN_METRIC_LABELS]
    if forbidden_labels:
        raise SystemExit(f"forbidden telemetry metric dimensions: {','.join(forbidden_labels)}")
    if labels != EXPECTED_METRIC_LABELS:
        raise SystemExit(
            f"telemetry metric labels must be exactly {','.join(EXPECTED_METRIC_LABELS)}"
        )

    fixture_text = _read_text_strict(fixture_path)
    fixture = load_json_strict(fixture_path)
    expected = fixture.get("expected") if isinstance(fixture, dict) else None
    if (
        not isinstance(fixture, dict)
        or not fixture.get("synthetic")
        or not isinstance(expected, dict)
        or not expected.get("sameCorrelation")
        or not expected.get("piiFree")
        or expected.get("queryText")
    ):
        raise SystemExit(f"invalid telemetry smoke fixture: {fixture_path}")
    if FIXTURE_PROHIBITED_RE.search(fixture_text):
        raise SystemExit("telemetry smoke fixture contains prohibited data")

    slo_text = _read_text_strict(repo_root / "infra/observability/slo-rules.yml")
    if not re.search(r"^  localDays: 7$", slo_text, re.MULTILINE):
        raise SystemExit("slo-rules.yml must set localDays: 7")

    tempo_text = _read_text_strict(repo_root / "infra/observability/tempo/tempo.yml")
    if "block_retention: 168h" not in tempo_text:
        raise SystemExit("tempo.yml must set block_retention: 168h")

    loki_text = _read_text_strict(repo_root / "infra/observability/loki/loki.yml")
    if "retention_period: 168h" not in loki_text:
        raise SystemExit("loki.yml must set retention_period: 168h")

    alerts_text = _read_text_strict(repo_root / "infra/observability/prometheus/alerts.yml")
    if "ServiceDown" not in alerts_text:
        raise SystemExit("alerts.yml must define ServiceDown")

    validate_kpi_freshness_static(repo_root)

    dashboard = load_json_strict(
        repo_root / "infra/observability/grafana/dashboards/foundation.json"
    )
    panels = dashboard.get("panels") if isinstance(dashboard, dict) else None
    if not isinstance(panels, list) or len(panels) < 3:
        raise SystemExit("foundation Grafana dashboard must define at least 3 panels")


def _http_get(url: str, timeout: float = 10.0) -> tuple[int, str]:
    request = urllib.request.Request(url, method="GET")
    with urllib.request.urlopen(request, timeout=timeout) as response:
        body = response.read().decode("utf-8")
        return int(response.status), body


def _check_ready(name: str, endpoint: str, *, attempts: int = 12, sleep_seconds: float = 1.0) -> None:
    for _ in range(attempts):
        try:
            status, _ = _http_get(endpoint, timeout=10.0)
            if 200 <= status < 400:
                return
        except (urllib.error.URLError, TimeoutError, OSError):
            pass
        time.sleep(sleep_seconds)
    raise SystemExit(f"telemetry readiness failed: {name} ({endpoint})")


def validate_kpi_freshness_runtime(prometheus_url: str) -> None:
    """Validate loaded AnalyticsKpiStale rule against live Prometheus."""
    endpoint = f"{prometheus_url.rstrip('/')}/api/v1/rules"
    try:
        status, body = _http_get(endpoint, timeout=10.0)
    except (urllib.error.URLError, TimeoutError, OSError) as exc:
        raise SystemExit(f"Prometheus rules API failed: {exc}") from exc
    if status != 200:
        raise SystemExit(f"Prometheus rules API failed: HTTP {status}")

    payload: Any = json.loads(body)
    if payload.get("status") != "success":
        raise SystemExit("Prometheus rules API did not return success")

    groups = (payload.get("data") or {}).get("groups") or []
    alerts = [
        rule
        for group in groups
        for rule in (group.get("rules") or [])
        if rule.get("name") == "AnalyticsKpiStale"
    ]
    if len(alerts) != 1:
        raise SystemExit("Prometheus must load exactly one KPI freshness alert")
    alert = alerts[0]
    if _normalize_expr(str(alert.get("query", ""))) != _normalize_expr(EXPECTED_KPI_EXPRESSION):
        raise SystemExit("loaded KPI freshness expression differs")
    if alert.get("health") != "ok":
        raise SystemExit("KPI freshness rule evaluation is unhealthy")
    if alert.get("lastError"):
        raise SystemExit("KPI freshness rule evaluation failed")
    if alert.get("labels") != {"severity": "warning"}:
        raise SystemExit("KPI alert labels must stay bounded")
    if alert.get("duration"):
        raise SystemExit("KPI freshness alert must signal the first observed non-current query")


def validate_runtime(
    *,
    prometheus_url: str,
    loki_url: str,
    tempo_url: str,
    alertmanager_url: str,
    grafana_url: str,
    correlation_id: str = "",
) -> None:
    """Validate live telemetry stack readiness, rules, queries, and correlation smoke."""
    _check_ready("prometheus", f"{prometheus_url}/-/ready")
    _check_ready("loki", f"{loki_url}/ready")
    _check_ready("tempo", f"{tempo_url}/ready")
    _check_ready("alertmanager", f"{alertmanager_url}/-/ready")
    _check_ready("grafana", f"{grafana_url}/api/health")

    validate_kpi_freshness_runtime(prometheus_url)

    rules_status, rules_body = _http_get(f"{prometheus_url}/api/v1/rules", timeout=10.0)
    if rules_status != 200 or not ((json.loads(rules_body).get("data") or {}).get("groups")):
        raise SystemExit("Prometheus has no loaded rule groups")

    dash_status, dash_body = _http_get(f"{grafana_url}/api/search", timeout=10.0)
    dashboards = json.loads(dash_body)
    if dash_status != 200 or not isinstance(dashboards, list) or not dashboards:
        raise SystemExit("Grafana has no provisioned dashboards")

    up_query = urllib.parse.urlencode({"query": 'up{job="services"} == 1'})
    up_status, up_body = _http_get(f"{prometheus_url}/api/v1/query?{up_query}", timeout=10.0)
    if up_status != 200 or not ((json.loads(up_body).get("data") or {}).get("result")):
        raise SystemExit('Prometheus query up{job="services"} == 1 returned no results')

    pg_query = urllib.parse.urlencode({"query": "pg_stat_statements_calls_total"})
    pg_status, pg_body = _http_get(f"{prometheus_url}/api/v1/query?{pg_query}", timeout=10.0)
    pg_results = (json.loads(pg_body).get("data") or {}).get("result")
    if pg_status != 200 or not pg_results:
        raise SystemExit("Prometheus query pg_stat_statements_calls_total returned no results")
    for result in pg_results:
        metric = result.get("metric") or {}
        if any(PG_STAT_FORBIDDEN_LABEL_RE.match(label) for label in metric):
            raise SystemExit("pg_stat_statements metric contains forbidden query label")

    if correlation_id:
        loki_body = ""
        loki_found = False
        for _ in range(300):
            now_ns = time.time_ns()
            start_ns = now_ns - 600_000_000_000
            params = urllib.parse.urlencode(
                {
                    "query": f'{{container=~".+"}} |= "{correlation_id}"',
                    "start": str(start_ns),
                    "end": str(now_ns),
                    "limit": "100",
                }
            )
            try:
                status, body = _http_get(
                    f"{loki_url}/loki/api/v1/query_range?{params}", timeout=10.0
                )
                if status == 200:
                    parsed = json.loads(body)
                    results = (parsed.get("data") or {}).get("result") or []
                    if results and "gateway-service" in json.dumps(results):
                        loki_body = body
                        loki_found = True
                        break
            except (urllib.error.URLError, json.JSONDecodeError, TimeoutError, OSError):
                pass
            time.sleep(1)
        if not loki_found:
            raise SystemExit(
                f"telemetry smoke failed: Loki has no gateway log for correlation {correlation_id}"
            )

        tempo_body = ""
        tempo_found = False
        for _ in range(300):
            params = urllib.parse.urlencode(
                {"q": f'{{.placement.correlation_id = "{correlation_id}"}}'}
            )
            try:
                status, body = _http_get(f"{tempo_url}/api/search?{params}", timeout=10.0)
                if status == 200:
                    parsed = json.loads(body)
                    raw_traces = parsed.get("traces")
                    traces = (
                        raw_traces
                        if isinstance(raw_traces, list)
                        else (raw_traces or {}).get("data", [])
                    )
                    if traces and "gateway-service" in json.dumps(traces):
                        tempo_body = body
                        tempo_found = True
                        break
            except (urllib.error.URLError, json.JSONDecodeError, TimeoutError, OSError):
                pass
            time.sleep(1)
        if not tempo_found:
            raise SystemExit(
                f"telemetry smoke failed: Tempo has no trace for correlation {correlation_id}"
            )

        for name, payload in (("Loki", loki_body), ("Tempo", tempo_body)):
            if RUNTIME_PROHIBITED_RE.search(payload):
                raise SystemExit(f"{name} telemetry payload contains prohibited data")


def main(argv: list[str] | None = None) -> int:
    """Run static and optional runtime telemetry smoke verification."""
    parser = argparse.ArgumentParser(description="Verify telemetry contracts and runtime smoke.")
    parser.add_argument("--root", type=Path, default=None, help="Repository root override.")
    args = parser.parse_args(argv)

    repo_root = (args.root or default_repo_root()).resolve()
    validate_static(repo_root)

    if os.environ.get("TELEMETRY_RUNTIME", "false") == "true":
        validate_runtime(
            prometheus_url=os.environ.get("PROMETHEUS_URL", "http://localhost:9090"),
            loki_url=os.environ.get("LOKI_URL", "http://localhost:3100"),
            tempo_url=os.environ.get("TEMPO_URL", "http://localhost:3200"),
            alertmanager_url=os.environ.get("ALERTMANAGER_URL", "http://localhost:9093"),
            grafana_url=os.environ.get("GRAFANA_URL", "http://localhost:3000"),
            correlation_id=os.environ.get("TELEMETRY_SMOKE_CORRELATION_ID", ""),
        )

    print("telemetry smoke contract passed")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except SystemExit:
        raise
    except Exception as exc:  # pragma: no cover - fail closed
        print(str(exc), file=sys.stderr)
        raise SystemExit(1) from exc
