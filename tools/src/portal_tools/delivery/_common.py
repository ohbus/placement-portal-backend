"""Shared constants and subprocess helpers for delivery and runtime verification."""

from __future__ import annotations

import os
import subprocess
import sys
from pathlib import Path
from typing import NoReturn

CORE_SERVICES: tuple[str, ...] = (
    "postgres",
    "kafka",
    "keycloak",
    "minio",
    "mailpit",
    "clamav",
)

APP_SERVICES: tuple[str, ...] = (
    "gateway-service",
    "platform-access-service",
    "admissions-student-service",
    "academics-attendance-service",
    "finance-service",
    "assessment-result-service",
    "communication-service",
    "document-service",
    "audit-service",
    "analytics-service",
    "admin-service",
)

TELEMETRY_SERVICES: tuple[str, ...] = (
    "prometheus",
    "grafana",
    "tempo",
    "loki",
    "alloy",
    "alertmanager",
    "postgres-exporter",
)

MIGRATION_SERVICES: tuple[str, ...] = (
    "platform-access-migration",
    "admissions-student-migration",
    "academics-attendance-migration",
    "finance-migration",
    "assessment-result-migration",
    "communication-migration",
    "document-migration",
    "audit-migration",
    "analytics-migration",
    "admin-db-init",
    "admin-migration",
)


def fail(message: str, code: int = 1) -> NoReturn:
    """Print an error message to stderr and exit with the given code."""
    print(message, file=sys.stderr)
    raise SystemExit(code)


def require_compose_args(
    project: str | None = None,
    compose_file: str | None = None,
    *,
    default_project: str | None = None,
) -> list[str]:
    """Build the base `docker compose` command, failing closed if project is unset."""
    resolved_project = project if project is not None else os.environ.get("COMPOSE_PROJECT_NAME", "")
    if not resolved_project:
        if default_project:
            resolved_project = default_project
        else:
            fail("COMPOSE_PROJECT_NAME is required")
    resolved_file = compose_file or os.environ.get("COMPOSE_FILE") or "compose.yaml"
    return ["docker", "compose", "-p", resolved_project, "-f", resolved_file]


def run_capture(
    cmd: list[str],
    *,
    cwd: Path | None = None,
    error_prefix: str | None = None,
) -> subprocess.CompletedProcess[str]:
    """Run a subprocess capturing stdout/stderr, failing closed on non-zero exit."""
    result = subprocess.run(cmd, cwd=cwd, capture_output=True, text=True, check=False)
    if result.returncode != 0:
        detail = result.stderr.strip() or result.stdout.strip() or f"exit code {result.returncode}"
        message = f"{error_prefix}: {detail}" if error_prefix else detail
        fail(message)
    return result
