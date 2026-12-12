"""Verify Distroless application and migration image contents via tar inspection."""

from __future__ import annotations

import argparse
import json
import os
from collections.abc import Sequence
from fnmatch import fnmatch
from typing import Any

from portal_tools.delivery._common import (
    fail,
    inspect_image_tar_members,
    require_compose_args,
    run_capture,
)

INFRA_INIT_SCRIPTS: dict[str, str] = {
    "postgres": "/opt/portal-infra/postgres_init.py",
    "admin-db-init": "/opt/portal-infra/postgres_init.py",
    "kafka-init": "/opt/portal-infra/kafka_init.py",
    "minio-init": "/opt/portal-infra/minio_init.py",
}

_INFRA_SERVICES = frozenset(INFRA_INIT_SCRIPTS)


def check_script_for_service(service: str) -> str:
    """Return the shell verification script for infra/init services only.

    App and migration services use tar inspection (verify_distroless_package); this
    function is kept for infra/init services that run python3 images with a real shell.
    """
    if service not in _INFRA_SERVICES:
        raise ValueError(
            f"check_script_for_service only applies to infra/init services, not: {service}"
        )
    script_path = INFRA_INIT_SCRIPTS[service]
    return f"set -eu; python3 --version >/dev/null; test -f {script_path}; test -s {script_path}"


def verify_distroless_package(image: str, service: str) -> None:
    """Verify a Distroless app or migration image via docker create+export tar inspection."""
    members = inspect_image_tar_members(image)
    names = {m.name for m in members}
    by_name = {m.name: m for m in members}

    if service.endswith("-migration"):
        # migration-runner jar must exist
        if not any(fnmatch(n, "app/migration-lib/migration-runner*.jar") for n in names):
            fail(f"{image}: missing app/migration-lib/migration-runner*.jar")
        # at least one lib jar
        if not any(fnmatch(n, "app/lib/*.jar") for n in names):
            fail(f"{image}: missing app/lib/*.jar")
        # all migration-lib jars must have non-empty sha256
        for name, member in by_name.items():
            if fnmatch(name, "app/migration-lib/*.jar") and (not member.sha256 or member.size == 0):
                fail(f"{image}: {name} is empty or unreadable")
        # jlink java binary must be present
        if "opt/java/bin/java" not in names:
            fail(f"{image}: missing opt/java/bin/java")
    else:
        # JVM app service
        if "opt/java/bin/java" not in names:
            fail(f"{image}: missing opt/java/bin/java")
        if "app/main-class" not in names:
            fail(f"{image}: missing app/main-class")
        # healthcheck jar must be bundled
        if not any(fnmatch(n, "app/lib/healthcheck-*.jar") for n in names):
            fail(f"{image}: missing app/lib/healthcheck-*.jar")
        # at least one lib jar with valid sha256
        lib_jars = [m for n, m in by_name.items() if fnmatch(n, "app/lib/*.jar")]
        if not lib_jars:
            fail(f"{image}: missing app/lib/*.jar")
        for member in lib_jars:
            if not member.sha256 or member.size == 0:
                fail(f"{image}: {member.name} is empty or unreadable")

    print(f"Package check passed: {image}")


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


def resolve_image_reference(config: Any, project: str, service: str) -> str:
    """Resolve Compose's image reference for a buildable service."""
    definition = config["services"][service]
    image = definition.get("image") if isinstance(definition, dict) else None
    return image if isinstance(image, str) and image else f"{project}-{service}"


def verify_docker_package(
    *,
    project: str | None = None,
    compose_file: str | None = None,
) -> None:
    """Verify every buildable Compose service has a valid packaged image."""
    project_name = project or os.environ.get("COMPOSE_PROJECT_NAME", "")
    if not project_name:
        fail("COMPOSE_PROJECT_NAME is required")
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
        image = resolve_image_reference(config, project_name, service)
        run_capture(
            ["docker", "image", "inspect", image, "--format", "{{.Id}}"],
            error_prefix=f"Docker package evidence missing image: {service}",
        )

        if service in _INFRA_SERVICES:
            # infra/init services have a real shell — use shell script verification
            check_script = check_script_for_service(service)
            run_capture(
                ["docker", "run", "--rm", "--entrypoint", "/bin/sh", image, "-c", check_script],
                error_prefix=f"Docker package evidence failed for {service}",
            )
            print(f"Docker package evidence passed: {service}")
        else:
            # Distroless app and migration services — use tar inspection (no shell)
            verify_distroless_package(image, service)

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
