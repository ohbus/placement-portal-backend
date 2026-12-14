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

CONVENTION_APPLY_RE = re.compile(r'pluginManager\.apply\("org\.graalvm\.buildtools\.native"\)')


def _native_plugin_versions(source: str) -> list[str]:
    """Collect active native plugin versions from Kotlin source."""
    tokens: list[tuple[str, str]] = []
    index = 0
    while index < len(source):
        if source.startswith("//", index):
            newline = source.find("\n", index + 2)
            index = len(source) if newline == -1 else newline + 1
        elif source.startswith("/*", index):
            depth = 1
            index += 2
            while index < len(source) and depth:
                if source.startswith("/*", index):
                    depth += 1
                    index += 2
                elif source.startswith("*/", index):
                    depth -= 1
                    index += 2
                else:
                    index += 1
        elif source.startswith('"""', index):
            end = source.find('"""', index + 3)
            content = source[index + 3 : end] if end != -1 else ""
            tokens.append(("string", content))
            index = len(source) if end == -1 else end + 3
        elif source[index] == '"':
            end = index + 1
            escaped = False
            while end < len(source):
                char = source[end]
                if char == '"' and not escaped:
                    break
                escaped = char == "\\" and not escaped
                if char != "\\":
                    escaped = False
                end += 1
            content = source[index + 1 : end] if end < len(source) else ""
            tokens.append(("string", content))
            index = end + 1 if end < len(source) else len(source)
        elif source[index].isspace():
            index += 1
        elif source[index].isidentifier() or source[index] == "_":
            end = index + 1
            while end < len(source) and (source[end].isalnum() or source[end] == "_"):
                end += 1
            tokens.append(("identifier", source[index:end]))
            index = end
        else:
            tokens.append(("symbol", source[index]))
            index += 1

    versions: list[str] = []
    prefix = "org.graalvm.buildtools:native-gradle-plugin:"
    for position in range(len(tokens) - 2):
        if (
            tokens[position][0] == "identifier"
            and tokens[position][1] in {"implementation", "testImplementation"}
            and tokens[position + 1] == ("symbol", "(")
            and tokens[position + 2][0] == "string"
        ):
            value = tokens[position + 2][1]
            if value.startswith(prefix):
                is_closed_implementation = (
                    tokens[position][1] == "implementation"
                    and position + 3 < len(tokens)
                    and tokens[position + 3] == ("symbol", ")")
                )
                versions.append(value[len(prefix) :] if is_closed_implementation else "")
    return versions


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
        or _native_plugin_versions(build_logic.read_text(encoding="utf-8")) != ["1.1.20"]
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
