"""Create private MinIO buckets idempotently for local Compose."""

from __future__ import annotations

import argparse
import os
import subprocess
import sys
from collections.abc import Sequence

MINIO_ENDPOINT = "http://minio:9000"
MINIO_ALIAS = "local"
BUCKETS: tuple[str, ...] = ("portal-documents", "portal-exports")


def _require_env(name: str) -> str:
    value = os.environ.get(name, "").strip()
    if not value:
        raise RuntimeError(f"required environment variable is missing or empty: {name}")
    return value


def create_buckets(
    *,
    endpoint: str = MINIO_ENDPOINT,
    alias: str = MINIO_ALIAS,
    buckets: Sequence[str] = BUCKETS,
) -> None:
    """Configure mc alias and ensure private MinIO buckets exist."""
    root_user = _require_env("MINIO_ROOT_USER")
    root_password = _require_env("MINIO_ROOT_PASSWORD")

    subprocess.run(
        ["mc", "alias", "set", alias, endpoint, root_user, root_password],
        check=True,
    )
    for bucket in buckets:
        subprocess.run(["mc", "mb", "--ignore-existing", f"{alias}/{bucket}"], check=True)
    for bucket in buckets:
        subprocess.run(["mc", "anonymous", "set", "none", f"{alias}/{bucket}"], check=True)


def main(argv: Sequence[str] | None = None) -> int:
    """CLI entrypoint for MinIO bucket initialization."""
    parser = argparse.ArgumentParser(description="Create private MinIO buckets.")
    parser.parse_args(argv)

    try:
        create_buckets()
    except subprocess.CalledProcessError as exc:
        cmd_name = exc.cmd[0] if isinstance(exc.cmd, (list, tuple)) and exc.cmd else "subprocess"
        print(f"ERROR: {cmd_name} failed with exit code {exc.returncode}", file=sys.stderr)
        return 1
    except (OSError, RuntimeError) as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
