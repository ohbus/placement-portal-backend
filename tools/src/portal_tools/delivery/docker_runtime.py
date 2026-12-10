"""Verify running application containers satisfy hardened Docker runtime invariants."""

from __future__ import annotations

import argparse
import json
from collections.abc import Sequence
from typing import Any

from portal_tools.delivery._common import APP_SERVICES, fail, require_compose_args, run_capture


def validate_runtime_container(service: str, container: Any) -> None:
    """Validate a single `docker inspect` container object against hardening invariants."""
    if not isinstance(container, dict):
        fail(f"{service}: invalid docker inspect container payload")

    state = container.get("State") or {}
    config = container.get("Config") or {}
    host = container.get("HostConfig") or {}

    if not state.get("Running") or (state.get("Health") or {}).get("Status") != "healthy":
        fail(f"{service}: container is not healthy")
    if config.get("User") != "65532:65532":
        fail(f"{service}: expected non-root user 65532:65532")
    if host.get("ReadonlyRootfs") is not True:
        fail(f"{service}: root filesystem is writable")
    if "ALL" not in (host.get("CapDrop") or []):
        fail(f"{service}: Linux capabilities are not fully dropped")
    if "no-new-privileges:true" not in (host.get("SecurityOpt") or []):
        fail(f"{service}: no-new-privileges is not enabled")
    hc_test = (config.get("Healthcheck") or {}).get("Test")
    if not hc_test:
        fail(f"{service}: explicit healthcheck is missing")
    if isinstance(hc_test, list) and hc_test and hc_test[0] == "CMD-SHELL":
        fail(f"{service}: healthcheck must use exec-form CMD, not CMD-SHELL")
    if not any(
        isinstance(value, str) and value.startswith("JAVA_TOOL_OPTIONS=")
        for value in (config.get("Env") or [])
    ):
        fail(f"{service}: controlled JAVA_TOOL_OPTIONS is missing")


def verify_docker_runtime(
    *,
    project: str | None = None,
    compose_file: str | None = None,
    services: Sequence[str] = APP_SERVICES,
) -> None:
    """Inspect all running application containers and enforce hardening invariants."""
    compose_cmd = require_compose_args(project=project, compose_file=compose_file)

    for service in services:
        ps_res = run_capture(
            [*compose_cmd, "--profile", "app", "ps", "-q", service],
            error_prefix=f"docker runtime evidence missing container: {service}",
        )
        container_id = ps_res.stdout.strip()
        if not container_id:
            fail(f"docker runtime evidence missing container: {service}")

        inspect_res = run_capture(
            ["docker", "inspect", container_id],
            error_prefix=f"docker inspect failed for {service}",
        )
        try:
            payload = json.loads(inspect_res.stdout)
        except json.JSONDecodeError as exc:
            fail(f"{service}: invalid docker inspect JSON: {exc}")

        if not isinstance(payload, list) or not payload:
            fail(f"{service}: empty docker inspect output")

        validate_runtime_container(service, payload[0])
        print(f"Docker runtime evidence passed: {service}")

    print("Docker-only application runtime evidence passed")


def main(argv: Sequence[str] | None = None) -> int:
    """CLI entrypoint matching `verify-docker-runtime.sh`."""
    parser = argparse.ArgumentParser(description="Verify hardened Docker runtime containers.")
    parser.add_argument("--project", default=None, help="Compose project name.")
    parser.add_argument("--compose-file", default=None, help="Path to compose file.")
    args = parser.parse_args(argv)

    verify_docker_runtime(project=args.project, compose_file=args.compose_file)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
