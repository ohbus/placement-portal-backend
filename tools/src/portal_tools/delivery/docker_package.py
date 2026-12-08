"""Verify Docker Compose packaged service and migration images."""

from __future__ import annotations

import argparse
import json
from collections.abc import Sequence
from typing import Any

from portal_tools.delivery._common import fail, require_compose_args, run_capture

INFRA_INIT_SCRIPTS: dict[str, str] = {
    "postgres": "/opt/portal-infra/postgres_init.py",
    "admin-db-init": "/opt/portal-infra/postgres_init.py",
    "kafka-init": "/opt/portal-infra/kafka_init.py",
    "minio-init": "/opt/portal-infra/minio_init.py",
}


def check_script_for_service(service: str) -> str:
    """Return the `/bin/sh -c` verification script for a buildable Compose service."""
    if service in INFRA_INIT_SCRIPTS:
        script_path = INFRA_INIT_SCRIPTS[service]
        return f"set -eu; python3 --version >/dev/null; test -f {script_path}; test -s {script_path}"
    if service.endswith("-migration"):
        return (
            "set -eu; "
            'jar=$(find /app/migration-lib -maxdepth 1 -type f -name "migration-runner*.jar" '
            "-print -quit); "
            'test -n "$jar"; test -s "$jar"; '
            'lib_jar=$(find /app/lib -maxdepth 1 -type f -name "*.jar" -print -quit); '
            'test -n "$lib_jar"; test -s "$lib_jar"; '
            'sha256sum /app/migration-lib/*.jar | awk "match(\\$1, /^[a-f0-9]{64}$/) '
            '{ found=1 } !match(\\$1, /^[a-f0-9]{64}$/) { bad=1 } END { exit((found && !bad) ? 0 : 1) }"'
        )
    return (
        "set -eu; "
        f"test -x /app/bin/{service}; "
        "jar=$(find /app/lib -maxdepth 1 -type f -name '*.jar' -print -quit); "
        'test -n "$jar"; test -s "$jar"; '
        "sha256sum /app/lib/*.jar | awk 'match($1, /^[a-f0-9]{64}$/) { found=1 } "
        "END { exit(found ? 0 : 1) }'"
    )


def extract_build_services(config: Any) -> list[str]:
    """Return service names with a `build` definition, failing closed if empty."""
    if not isinstance(config, dict) or not isinstance(config.get("services"), dict):
        fail("invalid compose configuration: missing services mapping")
    services = [
        name
        for name, definition in config["services"].items()
        if isinstance(definition, dict) and "build" in definition
    ]
    if not services:
        fail("no buildable services found in compose configuration")
    return services


def verify_docker_package(
    *,
    project: str | None = None,
    compose_file: str | None = None,
) -> None:
    """Verify every buildable Compose service has a packaged image with valid artifacts."""
    compose_cmd = require_compose_args(project=project, compose_file=compose_file)
    config_res = run_capture(
        [*compose_cmd, "--profile", "app", "--profile", "telemetry", "config", "--format", "json"],
        error_prefix="docker compose config failed",
    )
    try:
        config = json.loads(config_res.stdout)
    except json.JSONDecodeError as exc:
        fail(f"invalid compose JSON: {exc}")

    services = extract_build_services(config)

    for service in services:
        image_res = run_capture(
            [*compose_cmd, "--profile", "app", "--profile", "telemetry", "images", "-q", service],
            error_prefix=f"Docker package evidence missing image: {service}",
        )
        image = image_res.stdout.strip()
        if not image:
            fail(f"Docker package evidence missing image: {service}")

        check_script = check_script_for_service(service)

        run_capture(
            ["docker", "run", "--rm", "--entrypoint", "/bin/sh", image, "-c", check_script],
            error_prefix=f"Docker package evidence failed for {service}",
        )
        print(f"Docker package evidence passed: {service}")

    print("Docker-only packaged runtime evidence passed")


def main(argv: Sequence[str] | None = None) -> int:
    """CLI entrypoint matching `verify-docker-package.sh`."""
    parser = argparse.ArgumentParser(description="Verify Docker packaged service artifacts.")
    parser.add_argument("--project", default=None, help="Compose project name.")
    parser.add_argument("--compose-file", default=None, help="Path to compose file.")
    args = parser.parse_args(argv)

    verify_docker_package(project=args.project, compose_file=args.compose_file)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
