"""Verify OCI image metadata and packaged startup contracts."""

from __future__ import annotations

import argparse
import json
from collections.abc import Sequence
from typing import Any

from portal_tools.delivery._common import fail, run_capture


def validate_oci_config(image: str, service: str, config: Any) -> None:
    """Validate inspected Docker image Config JSON for non-root, env, entrypoint, and healthcheck."""
    if not isinstance(config, dict):
        fail(f"{image}: invalid image Config payload")

    user = config.get("User")
    if user != "10001:10001":
        fail(f"{image}: expected non-root user 10001:10001, got {user or '<unset>'}")

    env = config.get("Env")
    if not isinstance(env, list) or not any(
        isinstance(value, str) and value.startswith("JAVA_TOOL_OPTIONS=") for value in env
    ):
        fail(f"{image}: missing controlled JAVA_TOOL_OPTIONS")

    if not service:
        fail(f"{image}: service name is required for packaged startup checks")

    raw_entrypoint = config.get("Entrypoint")
    entrypoint = " ".join(str(part) for part in raw_entrypoint) if isinstance(raw_entrypoint, list) else ""

    if service.endswith("-migration"):
        if "MigrationRunner" not in entrypoint:
            fail(f"{image}: migration entrypoint must invoke MigrationRunner")
    else:
        if "/app/bin/$SERVICE" not in entrypoint and f"/app/bin/{service}" not in entrypoint:
            fail(f"{image}: service entrypoint must invoke /app/bin/$SERVICE")
        healthcheck = config.get("Healthcheck")
        test = healthcheck.get("Test") if isinstance(healthcheck, dict) else None
        if not isinstance(test, list) or not test or test[0] != "CMD-SHELL":
            fail(f"{image}: application image is missing a shell healthcheck")


def verify_oci_artifact(image: str, service: str) -> None:
    """Inspect an OCI image and verify packaged startup binary presence."""
    if not image:
        fail("image reference is required")
    if not service:
        fail(f"{image}: service name is required for packaged startup checks")

    inspect_result = run_capture(
        ["docker", "image", "inspect", image, "--format", "{{json .Config}}"],
        error_prefix=f"docker image inspect failed for {image}",
    )
    try:
        config = json.loads(inspect_result.stdout)
    except json.JSONDecodeError as exc:
        fail(f"{image}: invalid Config JSON from docker inspect: {exc}")

    validate_oci_config(image, service, config)
    print(f"OCI metadata passed: {image}")

    if not service.endswith("-migration"):
        run_capture(
            [
                "docker",
                "run",
                "--rm",
                "--entrypoint",
                "/bin/sh",
                image,
                "-c",
                f"test -x /app/bin/{service}",
            ],
            error_prefix=f"{image}: packaged binary check failed",
        )

    print(f"OCI packaged startup checks passed: {image}")


def main(argv: Sequence[str] | None = None) -> int:
    """CLI entrypoint matching `verify-oci-artifact.sh <image> <service>`."""
    parser = argparse.ArgumentParser(description="Verify OCI artifact metadata and startup binary.")
    parser.add_argument("image", help="OCI image reference.")
    parser.add_argument("service", nargs="?", default="", help="Target service or migration name.")
    args = parser.parse_args(argv)

    verify_oci_artifact(args.image, args.service)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
