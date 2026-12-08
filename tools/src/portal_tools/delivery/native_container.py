"""Verify a native service OCI container boots healthy without reflection errors."""

from __future__ import annotations

import argparse
import subprocess
import sys
import time
from collections.abc import Sequence

from portal_tools.delivery._common import fail, run_capture


def _inspect_field(container: str, fmt: str) -> str:
    result = subprocess.run(
        ["docker", "inspect", "--format", fmt, container],
        capture_output=True,
        text=True,
        check=False,
    )
    return result.stdout.strip() if result.returncode == 0 else ""


def verify_native_container(
    image: str,
    container: str,
    *,
    attempts: int = 20,
    wait_seconds: float = 1.0,
) -> None:
    """Start a native container with `--network none`, wait for healthy, and check logs."""
    if not image:
        fail("image reference is required")
    if not container:
        fail("container name is required")

    try:
        run_capture(
            [
                "docker",
                "run",
                "--detach",
                "--name",
                container,
                "--network",
                "none",
                "--env",
                "MICRONAUT_SERVER_PORT=8080",
                image,
            ],
            error_prefix=f"failed to start native container {image}",
        )

        for _ in range(attempts):
            state = _inspect_field(container, "{{.State.Status}}")
            health = _inspect_field(container, "{{if .State.Health}}{{.State.Health.Status}}{{end}}")
            if state == "running" and health == "healthy":
                logs = subprocess.run(
                    ["docker", "logs", container],
                    capture_output=True,
                    text=True,
                    check=False,
                )
                combined_logs = f"{logs.stdout}\n{logs.stderr}"
                if "UnsupportedFeatureError" in combined_logs:
                    fail(f"native container hit a startup reflection failure: {image}")
                print(f"native container healthcheck passed: {image}")
                return
            if state in {"exited", "dead"}:
                break
            time.sleep(wait_seconds)

        logs = subprocess.run(
            ["docker", "logs", container],
            capture_output=True,
            text=True,
            check=False,
        )
        if logs.stdout:
            print(logs.stdout, file=sys.stderr, end="")
        if logs.stderr:
            print(logs.stderr, file=sys.stderr, end="")
        fail(f"native container did not remain running: {image}")
    finally:
        subprocess.run(
            ["docker", "rm", "--force", container],
            capture_output=True,
            check=False,
        )


def main(argv: Sequence[str] | None = None) -> int:
    """CLI entrypoint matching `verify-native-container.sh <image> <container>`."""
    parser = argparse.ArgumentParser(description="Verify native container startup and health.")
    parser.add_argument("image", help="OCI image reference.")
    parser.add_argument("container", help="Temporary container name.")
    args = parser.parse_args(argv)

    verify_native_container(args.image, args.container)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
