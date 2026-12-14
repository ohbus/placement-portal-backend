"""Check GraalVM native-image availability and shared Gradle native conventions."""

from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
from collections.abc import Sequence
from pathlib import Path

from portal_tools.checks._common import default_repo_root
from portal_tools.delivery._common import APP_SERVICES, fail

# Skip comments and unrelated strings before collecting literal plugin versions.
NATIVE_PLUGIN_RE = re.compile(
    r'//[^\n]*|/\*.*?\*/|""".*?"""'
    r'|\bimplementation\s*\(\s*"org\.graalvm\.buildtools:native-gradle-plugin:([^"\n]*)"\s*\)'
    r'|"(?:\\.|[^"\\])*"',
    re.DOTALL,
)
CONVENTION_APPLY_RE = re.compile(r'pluginManager\.apply\("org\.graalvm\.buildtools\.native"\)')


def resolve_native_image_binary() -> str | None:
    """Locate `native-image` on PATH or under JAVA_HOME/bin."""
    found = shutil.which("native-image")
    if found:
        return found
    java_home = os.environ.get("JAVA_HOME", "")
    if java_home:
        candidate = Path(java_home) / "bin" / "native-image"
        if candidate.is_file() and os.access(candidate, os.X_OK):
            return str(candidate)
    return None


def check_native_capability(
    *,
    repo_root: Path | None = None,
    native_image_bin: str | None = None,
) -> None:
    """Verify native-image binary, shared native Gradle convention, and service build files."""
    root = repo_root or default_repo_root()
    binary = native_image_bin if native_image_bin is not None else resolve_native_image_binary()
    if not binary:
        fail("native-image capability unavailable: native-image executable not found", code=2)

    version_result = subprocess.run([binary, "--version"], check=False)
    if version_result.returncode != 0:
        fail(
            f"native-image capability unavailable: {binary} --version failed",
            code=2,
        )

    build_logic = root / "build-logic" / "build.gradle.kts"
    conventions = (
        root / "build-logic" / "src" / "main" / "kotlin" / "erp.service-conventions.gradle.kts"
    )
    if (
        not build_logic.is_file()
        or not conventions.is_file()
        or [
            match[1]
            for match in NATIVE_PLUGIN_RE.finditer(build_logic.read_text(encoding="utf-8"))
            if match[1] is not None
        ] != ["1.1.20"]
        or not CONVENTION_APPLY_RE.search(conventions.read_text(encoding="utf-8"))
    ):
        fail(
            "native-image capability unavailable: shared native executable convention is missing",
            code=2,
        )

    for service in APP_SERVICES:
        service_build = root / "services" / service / "build.gradle.kts"
        if not service_build.is_file() or service_build.stat().st_size == 0:
            fail(
                f"native-image capability unavailable: service build is missing: {service}",
                code=2,
            )

    print(f"native-image capability available with executable targets for {len(APP_SERVICES)} services")


def main(argv: Sequence[str] | None = None) -> int:
    """CLI entrypoint matching `check-native-image-capability.sh`."""
    parser = argparse.ArgumentParser(description="Check GraalVM native-image capability.")
    parser.add_argument("--repo-root", type=Path, default=None, help="Repository root override.")
    args = parser.parse_args(argv)

    check_native_capability(repo_root=args.repo_root)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
