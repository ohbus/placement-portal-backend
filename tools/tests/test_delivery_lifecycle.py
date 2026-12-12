"""Tests for delivery lifecycle modules (telemetry, stack_e2e, full_verification)."""

from __future__ import annotations

import json
import os
import shutil
import signal
import subprocess
import sys
from pathlib import Path
from typing import Any

import pytest

from portal_tools.checks._common import default_repo_root
from portal_tools.delivery import full_verification, stack_e2e, telemetry

REPO_ROOT = default_repo_root()

TELEMETRY_FILES = [
    "infra/observability/application-defaults.yml",
    "contracts/fixtures/telemetry-smoke.json",
    "infra/observability/slo-rules.yml",
    "infra/observability/tempo/tempo.yml",
    "infra/observability/loki/loki.yml",
    "infra/observability/prometheus/alerts.yml",
    "infra/observability/prometheus/alerts.test.yml",
    "infra/observability/grafana/dashboards/foundation.json",
]


def _copy_telemetry_tree(dst_root: Path) -> None:
    for relative in TELEMETRY_FILES:
        src = REPO_ROOT / relative
        dst = dst_root / relative
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, dst)


def test_telemetry_static_passes_on_repo() -> None:
    """Verify telemetry.py passes static validation against the repository."""
    result = subprocess.run(
        [sys.executable, "-m", "portal_tools.delivery.telemetry"],
        cwd=REPO_ROOT,
        capture_output=True,
        text=True,
        check=False,
    )
    assert result.returncode == 0, result.stderr
    assert "telemetry smoke contract passed" in result.stdout


def test_telemetry_rejects_forbidden_metric_labels(tmp_path: Path) -> None:
    """Verify telemetry.py fails closed when forbidden metric labels are configured."""
    _copy_telemetry_tree(tmp_path)
    defaults = tmp_path / "infra/observability/application-defaults.yml"
    content = defaults.read_text(encoding="utf-8")
    updated = content.replace(
        "include: [service, code, errorName, category, statusClass]",
        "include: [service, code, trace_id, category, statusClass]",
    )
    assert updated != content
    defaults.write_text(updated, encoding="utf-8")

    with pytest.raises(SystemExit, match="forbidden telemetry metric dimensions: trace_id"):
        telemetry.validate_static(tmp_path)


def test_telemetry_rejects_kpi_freshness_expression_drift(tmp_path: Path) -> None:
    """Verify telemetry.py fails closed when AnalyticsKpiStale expression drifts."""
    _copy_telemetry_tree(tmp_path)
    alerts = tmp_path / "infra/observability/prometheus/alerts.yml"
    content = alerts.read_text(encoding="utf-8")
    updated = content.replace("offset 5m", "offset 10m")
    assert updated != content
    alerts.write_text(updated, encoding="utf-8")

    with pytest.raises(SystemExit, match="KPI freshness rule expression changed"):
        telemetry.validate_static(tmp_path)


def test_telemetry_rejects_missing_kpi_fixture(tmp_path: Path) -> None:
    """Verify telemetry.py fails closed when a required KPI alert fixture is missing."""
    _copy_telemetry_tree(tmp_path)
    fixtures = tmp_path / "infra/observability/prometheus/alerts.test.yml"
    content = fixtures.read_text(encoding="utf-8")
    updated = content.replace("never projected KPI query alerts", "removed fixture")
    assert updated != content
    fixtures.write_text(updated, encoding="utf-8")

    with pytest.raises(SystemExit, match="missing KPI alert fixture: never projected KPI query alerts"):
        telemetry.validate_static(tmp_path)


def test_telemetry_rejects_prohibited_smoke_fixture_data(tmp_path: Path) -> None:
    """Verify telemetry.py rejects prohibited PII/query fields in telemetry-smoke.json."""
    _copy_telemetry_tree(tmp_path)
    fixture = tmp_path / "contracts/fixtures/telemetry-smoke.json"
    data = json.loads(fixture.read_text(encoding="utf-8"))
    data["forbidden"] = "email"
    fixture.write_text(json.dumps(data), encoding="utf-8")

    with pytest.raises(SystemExit, match="telemetry smoke fixture contains prohibited data"):
        telemetry.validate_static(tmp_path)


def test_stack_e2e_cli_help_and_uuid_validation() -> None:
    """Verify stack_e2e module CLI entrypoint and canonical UUID enforcement."""
    result = subprocess.run(
        [sys.executable, "-m", "portal_tools.delivery.stack_e2e", "--help"],
        cwd=REPO_ROOT,
        capture_output=True,
        text=True,
        check=False,
    )
    assert result.returncode == 0
    with pytest.raises(stack_e2e.StackE2EError, match="canonical UUID"):
        stack_e2e.require_uuid_values("not-a-uuid")


def test_full_verification_rejects_invalid_full_telemetry(tmp_path: Path) -> None:
    """Verify FULL_TELEMETRY values other than true/false fail with exit code 2."""
    rc = full_verification.run_full_verification(
        repo_root=REPO_ROOT,
        lock_root=tmp_path,
        env={"FULL_TELEMETRY": "maybe"},
    )
    assert rc == 2


def test_full_verification_rejects_existing_containers_without_teardown(tmp_path: Path) -> None:
    """Verify existing Compose containers for COMPOSE_PROJECT_NAME fail closed without teardown."""
    calls: list[list[str]] = []

    def fake_run(cmd: list[str], **_kwargs: Any) -> subprocess.CompletedProcess[str]:
        calls.append(cmd)
        if cmd == [
            "docker",
            "ps",
            "-aq",
            "--filter",
            "label=com.docker.compose.project=existing-proj",
        ]:
            return subprocess.CompletedProcess(cmd, 0, stdout="container-123\n", stderr="")
        raise AssertionError(f"unexpected command after collision: {cmd}")

    with pytest.raises(SystemExit, match="existing containers found"):
        full_verification.run_full_verification(
            repo_root=REPO_ROOT,
            lock_root=tmp_path,
            run_fn=fake_run,
            env={"COMPOSE_PROJECT_NAME": "existing-proj", "FULL_TELEMETRY": "true"},
        )

    assert calls == [
        [
            "docker",
            "ps",
            "-aq",
            "--filter",
            "label=com.docker.compose.project=existing-proj",
        ]
    ]
    assert list(tmp_path.iterdir()) == []


def test_full_verification_rejects_existing_volumes_without_teardown(tmp_path: Path) -> None:
    """Verify existing Docker volumes for COMPOSE_PROJECT_NAME fail closed without teardown."""
    calls: list[list[str]] = []

    def fake_run(cmd: list[str], **_kwargs: Any) -> subprocess.CompletedProcess[str]:
        calls.append(cmd)
        if cmd == [
            "docker",
            "ps",
            "-aq",
            "--filter",
            "label=com.docker.compose.project=existing-vol-proj",
        ]:
            return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")
        if cmd[:3] == ["docker", "volume", "ls"]:
            return subprocess.CompletedProcess(cmd, 0, stdout="existing-vol-proj_pgdata\n", stderr="")
        raise AssertionError(f"unexpected command after volume collision: {cmd}")

    with pytest.raises(SystemExit, match="existing volumes found"):
        full_verification.run_full_verification(
            repo_root=REPO_ROOT,
            lock_root=tmp_path,
            run_fn=fake_run,
            env={"COMPOSE_PROJECT_NAME": "existing-vol-proj", "FULL_TELEMETRY": "true"},
        )

    assert len(calls) == 2
    assert not any("down" in cmd for cmd in calls)
    assert list(tmp_path.iterdir()) == []


def test_full_verification_rejects_existing_networks_without_teardown(tmp_path: Path) -> None:
    """Verify existing Docker networks for COMPOSE_PROJECT_NAME fail closed."""
    calls: list[list[str]] = []

    def fake_run(cmd: list[str], **_kwargs: Any) -> subprocess.CompletedProcess[str]:
        calls.append(cmd)
        if cmd[:3] in (["docker", "ps", "-aq"], ["docker", "volume", "ls"]):
            return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")
        if cmd[:3] == ["docker", "network", "ls"]:
            return subprocess.CompletedProcess(cmd, 0, stdout="existing-network\n", stderr="")
        raise AssertionError(f"unexpected command after network collision: {cmd}")

    with pytest.raises(SystemExit, match="existing networks found"):
        full_verification.run_full_verification(
            repo_root=REPO_ROOT,
            lock_root=tmp_path,
            run_fn=fake_run,
            env={"COMPOSE_PROJECT_NAME": "existing-network-proj", "FULL_TELEMETRY": "true"},
        )

    assert not any("down" in cmd for cmd in calls)
    assert list(tmp_path.iterdir()) == []


def test_full_verification_rejects_concurrent_lock_without_touching_project(
    tmp_path: Path,
) -> None:
    """Verify concurrent lock for COMPOSE_PROJECT_NAME fails closed and preserves existing lock."""
    lock_dir = full_verification._lock_dir_for_project("locked-proj", tmp_path)
    lock_dir.mkdir()
    calls: list[list[str]] = []

    def fake_run(cmd: list[str], **_kwargs: Any) -> subprocess.CompletedProcess[str]:
        calls.append(cmd)
        return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")

    with pytest.raises(SystemExit, match="refusing to run concurrent verification"):
        full_verification.run_full_verification(
            repo_root=REPO_ROOT,
            lock_root=tmp_path,
            run_fn=fake_run,
            env={"COMPOSE_PROJECT_NAME": "locked-proj", "FULL_TELEMETRY": "true"},
        )

    assert calls == []
    assert lock_dir.is_dir()


def test_full_verification_tears_down_only_owned_project_on_failure(tmp_path: Path) -> None:
    """Verify failure after arming teardown cleans up only the owned project and releases lock."""
    calls: list[list[str]] = []
    config_payload = json.dumps(
        {
            "services": {
                "gateway-service": {"build": {}},
                "postgres": {},
            }
        }
    )

    def fake_run(cmd: list[str], **_kwargs: Any) -> subprocess.CompletedProcess[str]:
        calls.append(cmd)
        if cmd[:3] in (
            ["docker", "ps", "-aq"],
            ["docker", "volume", "ls"],
            ["docker", "network", "ls"],
        ):
            return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")
        if "config" in cmd:
            return subprocess.CompletedProcess(cmd, 0, stdout=config_payload, stderr="")
        if "up" in cmd:
            return subprocess.CompletedProcess(cmd, 1, stdout="", stderr="boom")
        return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")

    with pytest.raises(RuntimeError, match="command failed"):
        full_verification.run_full_verification(
            repo_root=REPO_ROOT,
            lock_root=tmp_path,
            run_fn=fake_run,
            env={"COMPOSE_PROJECT_NAME": "owned-fail-proj", "FULL_TELEMETRY": "false"},
        )

    down_calls = [cmd for cmd in calls if "down" in cmd]
    assert len(down_calls) == 1
    assert down_calls[0][:4] == ["docker", "compose", "-p", "owned-fail-proj"]
    assert "--volumes" in down_calls[0]
    assert "--remove-orphans" in down_calls[0]
    assert "--profile" in down_calls[0]
    assert "telemetry" not in down_calls[0]
    assert list(tmp_path.iterdir()) == []


def test_full_verification_reports_teardown_failure(tmp_path: Path) -> None:
    """Verify a non-zero teardown command is surfaced instead of ignored."""
    config_payload = json.dumps({"services": {"gateway-service": {"build": {}}}})

    def fake_run(cmd: list[str], **_kwargs: Any) -> subprocess.CompletedProcess[str]:
        if cmd[:3] in (
            ["docker", "ps", "-aq"],
            ["docker", "volume", "ls"],
            ["docker", "network", "ls"],
        ):
            return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")
        if "config" in cmd:
            return subprocess.CompletedProcess(cmd, 0, stdout=config_payload, stderr="")
        if "down" in cmd:
            return subprocess.CompletedProcess(cmd, 1, stdout="", stderr="teardown boom")
        return subprocess.CompletedProcess(cmd, 1, stdout="", stderr="verification boom")

    with pytest.raises(RuntimeError, match=r"docker compose .* down --volumes --remove-orphans"):
        full_verification.run_full_verification(
            repo_root=REPO_ROOT,
            lock_root=tmp_path,
            run_fn=fake_run,
            env={"COMPOSE_PROJECT_NAME": "teardown-fail-proj", "FULL_TELEMETRY": "false"},
        )

    assert list(tmp_path.iterdir()) == []


def test_full_verification_surfaces_teardown_oserror_and_releases_lock(tmp_path: Path) -> None:
    """Verify an OSError during armed teardown is surfaced and the lock is released."""
    calls: list[list[str]] = []
    config_payload = json.dumps({"services": {"gateway-service": {"build": {}}}})

    def fake_run(cmd: list[str], **_kwargs: Any) -> subprocess.CompletedProcess[str]:
        calls.append(cmd)
        if cmd[:3] in (
            ["docker", "ps", "-aq"],
            ["docker", "volume", "ls"],
            ["docker", "network", "ls"],
        ):
            return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")
        if "config" in cmd:
            return subprocess.CompletedProcess(cmd, 0, stdout=config_payload, stderr="")
        if "down" in cmd:
            raise OSError("teardown unavailable")
        return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")

    with pytest.raises(
        RuntimeError,
        match="teardown failed for project 'teardown-oserror-proj': teardown unavailable",
    ):
        full_verification.run_full_verification(
            repo_root=REPO_ROOT,
            lock_root=tmp_path,
            run_fn=fake_run,
            env={"COMPOSE_PROJECT_NAME": "teardown-oserror-proj", "FULL_TELEMETRY": "false"},
        )

    assert any("down" in cmd for cmd in calls)
    assert list(tmp_path.iterdir()) == []


def test_full_verification_tears_down_owned_project_on_sigterm(tmp_path: Path) -> None:
    """Verify SIGTERM tears down only the owned project and releases the lock."""
    calls: list[list[str]] = []
    config_payload = json.dumps({"services": {"gateway-service": {"build": {}}}})

    def fake_run(cmd: list[str], **_kwargs: Any) -> subprocess.CompletedProcess[str]:
        calls.append(cmd)
        if cmd[:3] in (
            ["docker", "ps", "-aq"],
            ["docker", "volume", "ls"],
            ["docker", "network", "ls"],
        ):
            return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")
        if "config" in cmd:
            return subprocess.CompletedProcess(cmd, 0, stdout=config_payload, stderr="")
        if "build" in cmd:
            os.kill(os.getpid(), signal.SIGTERM)
        return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")

    with pytest.raises(SystemExit) as exc_info:
        full_verification.run_full_verification(
            repo_root=REPO_ROOT,
            lock_root=tmp_path,
            run_fn=fake_run,
            env={"COMPOSE_PROJECT_NAME": "owned-sigterm-proj", "FULL_TELEMETRY": "true"},
        )

    assert exc_info.value.code == 128 + signal.SIGTERM
    down_calls = [cmd for cmd in calls if "down" in cmd]
    assert len(down_calls) == 1
    assert down_calls[0][:4] == ["docker", "compose", "-p", "owned-sigterm-proj"]
    assert "telemetry" in down_calls[0]
    assert list(tmp_path.iterdir()) == []


def test_full_verification_accepts_explicit_fresh_project_name(
    tmp_path: Path,
    capsys: pytest.CaptureFixture[str],
) -> None:
    """Verify explicit fresh COMPOSE_PROJECT_NAME runs all stages and tears down cleanly."""
    calls: list[list[str]] = []
    config_payload = json.dumps(
        {
            "services": {
                "gateway-service": {"build": {}},
                "platform-access-service": {"build": {}},
                "platform-access-migration": {},
            }
        }
    )

    def fake_run(cmd: list[str], **_kwargs: Any) -> subprocess.CompletedProcess[str]:
        calls.append(cmd)
        if cmd[:3] in (
            ["docker", "ps", "-aq"],
            ["docker", "volume", "ls"],
            ["docker", "network", "ls"],
        ):
            return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")
        if "config" in cmd:
            return subprocess.CompletedProcess(cmd, 0, stdout=config_payload, stderr="")
        if "ps" in cmd and "platform-access-migration" in cmd:
            return subprocess.CompletedProcess(
                cmd, 0, stdout="platform-access-migration|exited||0\n", stderr=""
            )
        return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")

    rc = full_verification.run_full_verification(
        repo_root=REPO_ROOT,
        lock_root=tmp_path,
        run_fn=fake_run,
        env={"COMPOSE_PROJECT_NAME": "fresh-proj-01", "FULL_TELEMETRY": "true"},
    )

    assert rc == 0
    assert "full isolated verification passed: project=fresh-proj-01" in capsys.readouterr().out
    assert any(cmd[-2:] == ["build", "gateway-service"] for cmd in calls)
    assert any(cmd[-2:] == ["build", "platform-access-service"] for cmd in calls)
    assert any("portal_tools.delivery.docker_package" in cmd for cmd in calls)
    assert any("portal_tools.delivery.migration_boundaries" in cmd for cmd in calls)
    assert any("portal_tools.delivery.stack_e2e" in cmd for cmd in calls)
    assert any("portal_tools.delivery.telemetry" in cmd for cmd in calls)
    assert any("down" in cmd and "fresh-proj-01" in cmd for cmd in calls)
    assert list(tmp_path.iterdir()) == []


def _valid_kpi_rule() -> dict[str, Any]:
    return {
        "name": "AnalyticsKpiStale",
        "query": telemetry.EXPECTED_KPI_EXPRESSION,
        "health": "ok",
        "lastError": "",
        "labels": {"severity": "warning"},
        "duration": 0,
    }


@pytest.mark.parametrize(
    ("status", "payload", "expected_match"),
    [
        (503, {}, "Prometheus rules API failed: HTTP 503"),
        (200, {"status": "error"}, "Prometheus rules API did not return success"),
        (
            200,
            {"status": "success", "data": {"groups": []}},
            "exactly one KPI freshness alert",
        ),
        (
            200,
            {
                "status": "success",
                "data": {"groups": [{"rules": [{**_valid_kpi_rule(), "query": "up == 0"}]}]},
            },
            "loaded KPI freshness expression differs",
        ),
        (
            200,
            {
                "status": "success",
                "data": {"groups": [{"rules": [{**_valid_kpi_rule(), "health": "err"}]}]},
            },
            "KPI freshness rule evaluation is unhealthy",
        ),
        (
            200,
            {
                "status": "success",
                "data": {"groups": [{"rules": [{**_valid_kpi_rule(), "lastError": "boom"}]}]},
            },
            "KPI freshness rule evaluation failed",
        ),
        (
            200,
            {
                "status": "success",
                "data": {
                    "groups": [
                        {
                            "rules": [
                                {
                                    **_valid_kpi_rule(),
                                    "labels": {"severity": "warning", "tenant": "t1"},
                                }
                            ]
                        }
                    ]
                },
            },
            "KPI alert labels must stay bounded",
        ),
        (
            200,
            {
                "status": "success",
                "data": {"groups": [{"rules": [{**_valid_kpi_rule(), "duration": 60}]}]},
            },
            "KPI freshness alert must signal the first observed non-current query",
        ),
    ],
)
def test_telemetry_validate_kpi_freshness_runtime_failures(
    monkeypatch: pytest.MonkeyPatch,
    status: int,
    payload: dict[str, Any],
    expected_match: str,
) -> None:
    """Verify validate_kpi_freshness_runtime fails closed on bad status or rule drift."""
    monkeypatch.setattr(
        telemetry,
        "_http_get",
        lambda _url, timeout=10.0: (status, json.dumps(payload)),
    )
    with pytest.raises(SystemExit, match=expected_match):
        telemetry.validate_kpi_freshness_runtime("http://prom.local:9090")


def _install_runtime_http_stub(
    monkeypatch: pytest.MonkeyPatch,
    *,
    pg_metric: dict[str, str] | None = None,
    loki_result: dict[str, Any] | None = None,
    tempo_trace: dict[str, Any] | None = None,
) -> None:
    def fake_http_get(url: str, timeout: float = 10.0) -> tuple[int, str]:
        if url.endswith(("/-/ready", "/ready", "/api/health")):
            return 200, "ok"
        if url.endswith("/api/v1/rules"):
            return 200, json.dumps(
                {"status": "success", "data": {"groups": [{"rules": [_valid_kpi_rule()]}]}}
            )
        if url.endswith("/api/search"):
            return 200, json.dumps([{"uid": "foundation"}])
        if "up%7Bjob%3D%22services%22%7D" in url:
            return 200, json.dumps({"status": "success", "data": {"result": [{"metric": {}}]}})
        if "pg_stat_statements_calls_total" in url:
            metric = pg_metric if pg_metric is not None else {"datname": "analytics"}
            return 200, json.dumps({"status": "success", "data": {"result": [{"metric": metric}]}})
        if "/loki/api/v1/query_range" in url:
            result = (
                loki_result
                if loki_result is not None
                else {"stream": {"container": "gateway-service"}, "values": [["1", "ok"]]}
            )
            return 200, json.dumps({"data": {"result": [result]}})
        if "/api/search?" in url:
            trace = tempo_trace if tempo_trace is not None else {"rootServiceName": "gateway-service"}
            return 200, json.dumps({"traces": [trace]})
        raise AssertionError(f"unexpected telemetry URL: {url}")

    monkeypatch.setattr(telemetry, "_http_get", fake_http_get)
    monkeypatch.setattr(telemetry.time, "sleep", lambda _seconds: None)


def test_telemetry_validate_runtime_rejects_forbidden_pg_stat_label(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """Verify validate_runtime fails closed when pg_stat_statements exposes query text labels."""
    _install_runtime_http_stub(monkeypatch, pg_metric={"query_text": "SELECT 1"})
    with pytest.raises(SystemExit, match="pg_stat_statements metric contains forbidden query label"):
        telemetry.validate_runtime(
            prometheus_url="http://prom.local:9090",
            loki_url="http://loki.local:3100",
            tempo_url="http://tempo.local:3200",
            alertmanager_url="http://am.local:9093",
            grafana_url="http://grafana.local:3000",
        )


@pytest.mark.parametrize(
    ("override", "expected_match"),
    [
        (
            {
                "loki_result": {
                    "stream": {"container": "gateway-service"},
                    "values": [["1", "secret=synthetic-leak"]],
                }
            },
            "Loki telemetry payload contains prohibited data",
        ),
        (
            {
                "tempo_trace": {
                    "rootServiceName": "gateway-service",
                    "tag": "email=synthetic@example.invalid",
                }
            },
            "Tempo telemetry payload contains prohibited data",
        ),
    ],
)
def test_telemetry_validate_runtime_rejects_prohibited_loki_and_tempo_payloads(
    monkeypatch: pytest.MonkeyPatch,
    override: dict[str, Any],
    expected_match: str,
) -> None:
    """Verify validate_runtime rejects prohibited PII/secret patterns in Loki and Tempo."""
    _install_runtime_http_stub(monkeypatch, **override)
    with pytest.raises(SystemExit, match=expected_match):
        telemetry.validate_runtime(
            prometheus_url="http://prom.local:9090",
            loki_url="http://loki.local:3100",
            tempo_url="http://tempo.local:3200",
            alertmanager_url="http://am.local:9093",
            grafana_url="http://grafana.local:3000",
            correlation_id="00000000-0000-4000-8000-000000000001",
        )


def _make_runner() -> stack_e2e.StackE2ERunner:
    return stack_e2e.StackE2ERunner(
        gateway_url="http://127.0.0.1:8080",
        keycloak_url="http://127.0.0.1:8081",
        compose_cmd=["docker", "compose", "-p", "unit-test"],
        correlation_id="00000000-0000-4000-8000-000000000099",
        traceparent="00-00000000000000000000000000000099-0000000000000001-01",
        run_id="unit01",
    )


def test_stack_e2e_domain_authentication_boundaries_fail_closed(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """Verify assert_domain_authentication_boundaries requires 401 on every domain probe."""
    runner = _make_runner()
    monkeypatch.setattr(
        runner,
        "_compose",
        lambda *_args, **_kwargs: f"127.0.0.1:{_args[-1]}",
    )
    monkeypatch.setattr(runner, "_request_status", lambda *_args, **_kwargs: (401, b""))
    runner.assert_domain_authentication_boundaries()

    monkeypatch.setattr(runner, "_request_status", lambda *_args, **_kwargs: (200, b"{}"))
    with pytest.raises(stack_e2e.StackE2EError, match="expected HTTP 401"):
        runner.assert_domain_authentication_boundaries()


def test_stack_e2e_assert_lifecycle_kpi_applied_and_duplicate_paths(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """Verify _assert_lifecycle_kpi handles APPLIED, automatic DUPLICATE, and mismatches."""
    event_id = "00000000-0000-4000-8000-000000000123"
    kpi = "results-published"

    def run_case(
        *,
        automatic: bool,
        before: dict[str, Any],
        accepted: dict[str, Any],
        after: dict[str, Any],
    ) -> None:
        runner = _make_runner()

        def fake_compose(*args: str, **_kwargs: Any) -> str:
            if args[-1] == "academics":
                return json.dumps(
                    {
                        "eventId": event_id,
                        "type": "ResultPublished",
                        "institutionId": stack_e2e.INSTITUTION_ID,
                        "occurredAt": "2026-01-01T00:00:00Z",
                        "correlationId": runner.correlation_id,
                        "data": {},
                    }
                )
            if args[-1] == "analytics":
                return ""
            raise AssertionError(f"unexpected compose args: {args}")

        responses = iter(
            [
                (200, json.dumps(before).encode("utf-8")),
                (202, json.dumps(accepted).encode("utf-8")),
                (200, json.dumps(after).encode("utf-8")),
            ]
        )
        monkeypatch.setattr(runner, "_compose", fake_compose)
        monkeypatch.setattr(runner, "_request_status", lambda *_args, **_kwargs: next(responses))
        runner._assert_lifecycle_kpi(
            "ResultPublished",
            kpi,
            "academics",
            "academics_outbox",
            "agg-1",
            automatic=automatic,
        )

    valid_before = {
        "institutionId": stack_e2e.INSTITUTION_ID,
        "kpiId": kpi,
        "value": 1,
        "freshness": "FRESH",
        "lastEventId": "00000000-0000-4000-8000-000000000122",
    }
    valid_after = {
        "institutionId": stack_e2e.INSTITUTION_ID,
        "kpiId": kpi,
        "value": 2,
        "freshness": "FRESH",
        "lastEventId": event_id,
    }

    run_case(
        automatic=False,
        before=valid_before,
        accepted={"applied": True, "outcome": "APPLIED", "kpiId": kpi},
        after=valid_after,
    )
    run_case(
        automatic=True,
        before={**valid_before, "value": 2, "lastEventId": event_id},
        accepted={"applied": False, "outcome": "DUPLICATE"},
        after=valid_after,
    )

    with pytest.raises(stack_e2e.StackE2EError, match="lifecycle event was not applied"):
        run_case(
            automatic=False,
            before=valid_before,
            accepted={"applied": False, "outcome": "DUPLICATE"},
            after=valid_after,
        )

    with pytest.raises(stack_e2e.StackE2EError, match="wrong KPI"):
        run_case(
            automatic=False,
            before=valid_before,
            accepted={"applied": True, "outcome": "APPLIED", "kpiId": "other-kpi"},
            after=valid_after,
        )

    with pytest.raises(stack_e2e.StackE2EError, match="did not increase by one"):
        run_case(
            automatic=False,
            before=valid_before,
            accepted={"applied": True, "outcome": "APPLIED", "kpiId": kpi},
            after={**valid_after, "freshness": "STALE"},
        )
