"""Isolated full-stack Compose verification with project-name locking and teardown."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import signal
import subprocess
import sys
import tempfile
import uuid
from collections.abc import Callable
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from portal_tools.checks._common import default_repo_root

CommandRunner = Callable[..., subprocess.CompletedProcess[str]]


def _lock_dir_for_project(project: str, lock_root: Path) -> Path:
    safe_name = re.sub(r"[^A-Za-z0-9._-]", "_", project)[:64] or "project"
    digest = hashlib.sha256(project.encode("utf-8")).hexdigest()[:12]
    return lock_root / f"portal-full-verification-{safe_name}-{digest}.lock"


def _default_run(
    cmd: list[str],
    *,
    env: dict[str, str] | None = None,
    cwd: Path | None = None,
    capture_output: bool = False,
) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        cmd,
        env=env,
        cwd=cwd,
        capture_output=capture_output,
        text=True,
        check=False,
    )


def _run_checked(
    run_fn: CommandRunner,
    cmd: list[str],
    *,
    env: dict[str, str] | None = None,
    cwd: Path | None = None,
    capture_output: bool = False,
) -> subprocess.CompletedProcess[str]:
    result = run_fn(cmd, env=env, cwd=cwd, capture_output=capture_output)
    if result.returncode != 0:
        detail = result.stderr.strip() if capture_output and result.stderr else ""
        msg = f"command failed ({result.returncode}): {' '.join(cmd)}"
        if detail:
            msg = f"{msg}\n{detail}"
        raise RuntimeError(msg)
    return result


def _inspect_existing_project_resources(project: str, run_fn: CommandRunner) -> None:
    containers = run_fn(
        [
            "docker",
            "ps",
            "-aq",
            "--filter",
            f"label=com.docker.compose.project={project}",
        ],
        capture_output=True,
    )
    if containers.returncode != 0:
        raise SystemExit(
            f"failed to inspect existing Compose containers for project '{project}': "
            f"{(containers.stderr or '').strip()}"
        )
    if (containers.stdout or "").strip():
        raise SystemExit(
            f"refusing to reuse Compose project '{project}': existing containers found"
        )

    volumes = run_fn(
        [
            "docker",
            "volume",
            "ls",
            "--filter",
            f"label=com.docker.compose.project={project}",
            "-q",
        ],
        capture_output=True,
    )
    if volumes.returncode != 0:
        raise SystemExit(
            f"failed to inspect existing Docker volumes for project '{project}': "
            f"{(volumes.stderr or '').strip()}"
        )
    if (volumes.stdout or "").strip():
        raise SystemExit(
            f"refusing to reuse Compose project '{project}': existing volumes found"
        )

    networks = run_fn(
        [
            "docker",
            "network",
            "ls",
            "--filter",
            f"label=com.docker.compose.project={project}",
            "-q",
        ],
        capture_output=True,
    )
    if networks.returncode != 0:
        raise SystemExit(
            f"failed to inspect existing Docker networks for project '{project}': "
            f"{(networks.stderr or '').strip()}"
        )
    if (networks.stdout or "").strip():
        raise SystemExit(
            f"refusing to reuse Compose project '{project}': existing networks found"
        )


def run_full_verification(
    *,
    repo_root: Path | None = None,
    lock_root: Path | None = None,
    run_fn: CommandRunner = _default_run,
    env: dict[str, str] | None = None,
) -> int:
    """Run isolated full-stack verification with fail-closed project locking and teardown."""
    active_env = dict(os.environ if env is None else env)
    root = (repo_root or default_repo_root()).resolve()

    full_telemetry = active_env.get("FULL_TELEMETRY", "true")
    if full_telemetry not in {"true", "false"}:
        print("FULL_TELEMETRY must be true or false", file=sys.stderr)
        return 2

    project = active_env.get("COMPOSE_PROJECT_NAME") or (
        f"placement-portal-full-{datetime.now(UTC).strftime('%Y%m%d%H%M%S')}-{os.getpid()}"
    )
    compose_file = active_env.get("COMPOSE_FILE") or str(root / "compose.yaml")
    compose_base = ["docker", "compose", "-p", project, "-f", compose_file]
    profile_args = ["--profile", "app"]
    if full_telemetry == "true":
        profile_args.extend(["--profile", "telemetry"])

    active_env["COMPOSE_PROJECT_NAME"] = project
    active_env["COMPOSE_FILE"] = compose_file

    resolved_lock_root = (lock_root or Path(tempfile.gettempdir())).resolve()
    resolved_lock_root.mkdir(parents=True, exist_ok=True)
    lock_dir = _lock_dir_for_project(project, resolved_lock_root)

    lock_acquired = False
    teardown_armed = False
    teardown_error: RuntimeError | None = None

    def _handle_signal(signum: int, _frame: Any) -> None:
        raise SystemExit(128 + signum)

    prev_sigint = signal.getsignal(signal.SIGINT)
    prev_sigterm = signal.getsignal(signal.SIGTERM)
    signal.signal(signal.SIGINT, _handle_signal)
    signal.signal(signal.SIGTERM, _handle_signal)

    try:
        try:
            lock_dir.mkdir(parents=False, exist_ok=False)
            lock_acquired = True
        except FileExistsError as exc:
            raise SystemExit(
                f"refusing to run concurrent verification for Compose project '{project}': "
                f"lock exists at {lock_dir}"
            ) from exc

        _inspect_existing_project_resources(project, run_fn)
        teardown_armed = True

        config_result = _run_checked(
            run_fn,
            [*compose_base, *profile_args, "config", "--format", "json"],
            env=active_env,
            capture_output=True,
        )
        services = json.loads(config_result.stdout)["services"]
        build_services = [name for name, svc in services.items() if "build" in svc]

        # Serialize builds to avoid concurrent Gradle daemons exhausting Docker memory.
        for service in build_services:
            _run_checked(run_fn, [*compose_base, *profile_args, "build", service], env=active_env)

        _run_checked(run_fn, [*compose_base, *profile_args, "up", "-d"], env=active_env)

        for target in ("infra-health", "stack-health", "docker-runtime-evidence"):
            _run_checked(
                run_fn,
                ["make", "-C", str(root), f"COMPOSE_PROJECT_NAME={project}", target],
                env=active_env,
            )

        _run_checked(
            run_fn,
            [sys.executable, "-m", "portal_tools.delivery.docker_package"],
            env=active_env,
            cwd=root,
        )

        migration_services = [name for name in services if name.endswith("-migration")]
        for service in migration_services:
            ps_result = _run_checked(
                run_fn,
                [
                    *compose_base,
                    *profile_args,
                    "ps",
                    "--all",
                    "--format",
                    "{{.Service}}|{{.State}}|{{.Health}}|{{.ExitCode}}",
                    service,
                ],
                env=active_env,
                capture_output=True,
            )
            row = (ps_result.stdout or "").strip()
            if row != f"{service}|exited||0":
                print(f"migration verification failed: {service}\n{row}", file=sys.stderr)
                return 1

        _run_checked(
            run_fn,
            [sys.executable, "-m", "portal_tools.delivery.migration_boundaries"],
            env=active_env,
            cwd=root,
        )

        correlation_id = str(uuid.uuid4())
        e2e_env = {
            **active_env,
            "GATEWAY_URL": active_env.get("GATEWAY_URL", "http://localhost:8080"),
            "KEYCLOAK_URL": active_env.get("KEYCLOAK_URL", "http://localhost:8180"),
            "TELEMETRY_SMOKE_CORRELATION_ID": correlation_id,
        }
        _run_checked(
            run_fn,
            [sys.executable, "-m", "portal_tools.delivery.stack_e2e"],
            env=e2e_env,
            cwd=root,
        )

        if full_telemetry == "true":
            telemetry_env = {
                **active_env,
                "TELEMETRY_RUNTIME": "true",
                "TELEMETRY_SMOKE_CORRELATION_ID": correlation_id,
            }
            _run_checked(
                run_fn,
                [sys.executable, "-m", "portal_tools.delivery.telemetry"],
                env=telemetry_env,
                cwd=root,
            )

        print(f"full isolated verification passed: project={project}")
        return 0
    finally:
        signal.signal(signal.SIGINT, prev_sigint)
        signal.signal(signal.SIGTERM, prev_sigterm)
        if teardown_armed:
            try:
                _run_checked(
                    run_fn,
                    [*compose_base, *profile_args, "down", "--volumes", "--remove-orphans"],
                    env=active_env,
                    capture_output=True,
                )
            except RuntimeError as exc:
                teardown_error = exc
            except (OSError, subprocess.SubprocessError) as exc:
                teardown_error = RuntimeError(
                    f"teardown failed for project '{project}': {exc}"
                )
        if lock_acquired:
            try:
                lock_dir.rmdir()
            except OSError:
                pass
        if teardown_error is not None:
            raise teardown_error


def main(argv: list[str] | None = None) -> int:
    """CLI entrypoint for full isolated Compose verification."""
    parser = argparse.ArgumentParser(description="Run isolated full-stack Compose verification.")
    parser.add_argument("--root", type=Path, default=None, help="Repository root override.")
    args = parser.parse_args(argv)
    return run_full_verification(repo_root=args.root)


if __name__ == "__main__":
    raise SystemExit(main())
