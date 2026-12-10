"""Shared constants and subprocess helpers for delivery and runtime verification."""

from __future__ import annotations

import hashlib
import os
import subprocess
import sys
import tarfile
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


# ---------------------------------------------------------------------------
# Distroless image tar inspection
# ---------------------------------------------------------------------------

class TarMember:
    """Lightweight record for a single entry in a docker export tar stream."""

    __slots__ = ("mode", "name", "sha256", "size")

    def __init__(self, name: str, mode: int, size: int, sha256: str | None) -> None:
        self.name = name
        self.mode = mode
        self.size = size
        self.sha256 = sha256


_SHELL_PATHS: frozenset[str] = frozenset({
    "bin/sh", "bin/bash", "usr/bin/bash", "usr/bin/sh",
})


def inspect_image_tar_members(image: str) -> list[TarMember]:
    """Export a container filesystem as a tar stream and return all member records.

    Uses docker create + docker export (streamed), then docker rm -f in finally.
    Fails closed if any shell binary (bin/sh, bin/bash) is found in a Distroless image.
    """
    create_res = subprocess.run(
        ["docker", "create", image],
        capture_output=True,
        text=True,
        check=False,
    )
    if create_res.returncode != 0:
        fail(f"{image}: docker create failed: {create_res.stderr.strip()}")
    container_id = create_res.stdout.strip()

    members: list[TarMember] = []
    try:
        export_proc = subprocess.Popen(
            ["docker", "export", container_id],
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
        assert export_proc.stdout is not None
        with tarfile.open(fileobj=export_proc.stdout, mode="r|") as tf:
            for member in tf:
                sha: str | None = None
                if member.isfile() and member.size > 0:
                    f_obj = tf.extractfile(member)
                    if f_obj is not None:
                        sha = hashlib.sha256(f_obj.read()).hexdigest()
                members.append(TarMember(
                    name=member.name.lstrip("./"),
                    mode=member.mode,
                    size=member.size,
                    sha256=sha,
                ))
        export_proc.wait()
    finally:
        subprocess.run(
            ["docker", "rm", "-f", container_id],
            capture_output=True,
            check=False,
        )

    shell_found = [m.name for m in members if m.name in _SHELL_PATHS]
    if shell_found:
        fail(f"{image}: Distroless image must not contain shell binaries: {shell_found}")

    return members
