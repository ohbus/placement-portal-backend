"""Validate Docker Compose configuration topology and healthchecks."""

from __future__ import annotations

import argparse
import json
import sys
from collections.abc import Sequence
from typing import Any

from portal_tools.delivery._common import (
    APP_SERVICES,
    CORE_SERVICES,
    MIGRATION_SERVICES,
    TELEMETRY_SERVICES,
    fail,
    require_compose_args,
    run_capture,
)

LONG_RUNNING_SERVICES: tuple[str, ...] = (*CORE_SERVICES, *APP_SERVICES, *TELEMETRY_SERVICES)


def validate_compose_config(
    config: Any,
    *,
    long_running: Sequence[str] = LONG_RUNNING_SERVICES,
    migrations: Sequence[str] = MIGRATION_SERVICES,
) -> list[str]:
    """Return a list of topology/healthcheck validation errors for a Compose JSON config."""
    if not isinstance(config, dict) or not isinstance(config.get("services"), dict):
        return ["invalid compose configuration: missing services mapping"]

    services: dict[str, Any] = config["services"]
    invalid_tmpfs: list[tuple[str, Any]] = []
    implicit: list[tuple[str, str]] = []

    for service, definition in services.items():
        if not isinstance(definition, dict):
            continue
        for mount in definition.get("tmpfs") or []:
            if not isinstance(mount, str) or not mount.startswith("/"):
                invalid_tmpfs.append((service, mount))
        depends_on = definition.get("depends_on") or {}
        if isinstance(depends_on, dict):
            for dependency, condition in depends_on.items():
                if (
                    not isinstance(condition, dict)
                    or condition.get("condition", "service_started") == "service_started"
                ):
                    implicit.append((service, str(dependency)))

    missing = [
        service
        for service in long_running
        if service not in services
        or not isinstance(services[service], dict)
        or "healthcheck" not in services[service]
    ]
    missing_migrations = [
        service
        for service in migrations
        if service not in services
        or not isinstance(services[service], dict)
        or services[service].get("restart") != "no"
    ]

    return [
        *[f"invalid tmpfs mount: {service} -> {mount}" for service, mount in invalid_tmpfs],
        *[f"missing healthcheck: {service}" for service in missing],
        *[f"migration is not one-shot: {service}" for service in missing_migrations],
        *[f"implicit service_started dependency: {service} -> {dep}" for service, dep in implicit],
    ]


def main(argv: Sequence[str] | None = None) -> int:
    """Validate resolved Docker Compose configuration."""
    parser = argparse.ArgumentParser(description="Validate Docker Compose configuration.")
    parser.add_argument("--project", default=None, help="Compose project name.")
    parser.add_argument("--compose-file", default=None, help="Path to compose file.")
    parser.add_argument(
        "--stdin",
        action="store_true",
        help="Read resolved Compose JSON from stdin instead of invoking docker compose.",
    )
    args = parser.parse_args(argv)

    if args.stdin:
        raw = sys.stdin.read()
    else:
        compose_cmd = require_compose_args(
            project=args.project,
            compose_file=args.compose_file,
            default_project="placement-portal-local",
        )
        result = run_capture(
            [*compose_cmd, "--profile", "app", "--profile", "telemetry", "config", "--format", "json"],
            error_prefix="docker compose config failed",
        )
        raw = result.stdout

    try:
        config = json.loads(raw)
    except json.JSONDecodeError as exc:
        fail(f"invalid compose JSON: {exc}")

    errors = validate_compose_config(config)
    if errors:
        fail("\n".join(errors))

    print("compose configuration passed")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
