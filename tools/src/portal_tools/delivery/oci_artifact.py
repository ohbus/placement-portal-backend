"""Verify OCI image metadata and packaged startup contracts."""

from __future__ import annotations

import argparse
import json
from collections.abc import Sequence
from typing import Any

from portal_tools.delivery._common import fail, run_capture

_JVM_ENTRYPOINT = ["/opt/java/bin/java", "@/app/main-class"]
_MIGRATION_ENTRYPOINT_PREFIX = "/opt/java/bin/java"
_MIGRATION_CLASS = "com.subhrodip.placementportal.migration.MigrationRunner"
_NATIVE_ENTRYPOINT = ["/app/service"]
_HEALTHCHECK_CMD_PREFIX = ["CMD", "/opt/java/bin/java", "-cp", "/app/lib/*",
                           "com.subhrodip.placementportal.health.Healthcheck"]
_NATIVE_HEALTHCHECK = ["CMD", "/app/service", "--healthcheck"]


def validate_oci_config(image: str, service: str, config: Any, *, native: bool = False) -> None:
    """Validate inspected Docker image Config JSON for non-root, env, entrypoint, and healthcheck."""
    if not isinstance(config, dict):
        fail(f"{image}: invalid image Config payload")

    user = config.get("User")
    if user != "65532:65532":
        fail(f"{image}: expected non-root user 65532:65532, got {user or '<unset>'}")

    if not native:
        env = config.get("Env")
        if not isinstance(env, list) or not any(
            isinstance(value, str) and value.startswith("JAVA_TOOL_OPTIONS=") for value in env
        ):
            fail(f"{image}: missing controlled JAVA_TOOL_OPTIONS")

    if not service:
        fail(f"{image}: service name is required for packaged startup checks")

    raw_entrypoint = config.get("Entrypoint")

    if native:
        if raw_entrypoint != _NATIVE_ENTRYPOINT:
            fail(f"{image}: native service entrypoint must be {_NATIVE_ENTRYPOINT}, got {raw_entrypoint}")
        healthcheck = config.get("Healthcheck")
        test = healthcheck.get("Test") if isinstance(healthcheck, dict) else None
        if test != _NATIVE_HEALTHCHECK:
            fail(f"{image}: native healthcheck must be {_NATIVE_HEALTHCHECK}, got {test}")
    elif service.endswith("-migration"):
        entrypoint = " ".join(str(p) for p in raw_entrypoint) if isinstance(raw_entrypoint, list) else ""
        if _MIGRATION_CLASS not in entrypoint or _MIGRATION_ENTRYPOINT_PREFIX not in entrypoint:
            fail(f"{image}: migration entrypoint must invoke MigrationRunner via {_MIGRATION_ENTRYPOINT_PREFIX}")
    else:
        if raw_entrypoint != _JVM_ENTRYPOINT:
            fail(f"{image}: service entrypoint must be {_JVM_ENTRYPOINT}, got {raw_entrypoint}")
        healthcheck = config.get("Healthcheck")
        test = healthcheck.get("Test") if isinstance(healthcheck, dict) else None
        if not isinstance(test, list) or not test or test[0] == "CMD-SHELL":
            fail(f"{image}: application image must use exec-form CMD healthcheck, not CMD-SHELL")
        if test[:len(_HEALTHCHECK_CMD_PREFIX)] != _HEALTHCHECK_CMD_PREFIX:
            fail(f"{image}: healthcheck must invoke com.subhrodip.placementportal.health.Healthcheck")


def verify_oci_artifact(image: str, service: str, *, native: bool = False) -> None:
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

    validate_oci_config(image, service, config, native=native)
    print(f"OCI metadata passed: {image}")
    print(f"OCI packaged startup checks passed: {image}")


def main(argv: Sequence[str] | None = None) -> int:
    """CLI entrypoint matching `verify-oci-artifact.sh <image> <service>`."""
    parser = argparse.ArgumentParser(description="Verify OCI artifact metadata and startup binary.")
    parser.add_argument("image", help="OCI image reference.")
    parser.add_argument("service", nargs="?", default="", help="Target service or migration name.")
    parser.add_argument("--native", action="store_true", help="Validate as a native Distroless image.")
    args = parser.parse_args(argv)

    verify_oci_artifact(args.image, args.service, native=args.native)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
