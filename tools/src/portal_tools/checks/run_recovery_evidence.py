"""Run every named synthetic recovery test from the checked-in evidence catalog."""

from __future__ import annotations

import json
import os
import subprocess
from collections import defaultdict
from pathlib import Path
from typing import NoReturn


def fail(message: str) -> NoReturn:
    raise SystemExit(f"recovery evidence run failed: {message}")


def references(root: Path) -> dict[str, list[str]]:
    fixture = json.loads(
        (root / "contracts" / "fixtures" / "recovery-evidence.json").read_text(encoding="utf-8")
    )
    grouped: dict[str, list[str]] = defaultdict(list)
    for scenario in fixture["scenarios"]:
        for reference in scenario["evidence"]:
            source, method = reference.split("#", 1)
            source_path = root / source
            marker = "/src/test/java/"
            if not source_path.is_file() and marker in source:
                source = source.replace(marker, "/src/test/kotlin/").removesuffix(".java") + ".kt"
                source_path = root / source
                marker = "/src/test/kotlin/"
            if marker not in source:
                fail(f"test source is not under src/test/java or src/test/kotlin: {source}")
            module = source.split("/", 2)[1]
            suffix = ".java" if source.endswith(".java") else ".kt"
            qualified = source.split(marker, 1)[1].removesuffix(suffix).replace("/", ".")
            grouped[module].append(f"{qualified}.{method}")
            if not source_path.is_file() or method not in source_path.read_text(encoding="utf-8"):
                fail(f"missing named evidence method: {reference}")
    return grouped


def main(root: Path | None = None) -> None:
    target_root = root if root is not None else Path(__file__).resolve().parents[4]
    grouped = references(target_root)
    if os.environ.get("TESTCONTAINERS_ENABLED", "").lower() != "true":
        fail("set TESTCONTAINERS_ENABLED=true to run Docker-backed recovery evidence")
    gradle = str(target_root / "gradlew")
    for module, tests in sorted(grouped.items()):
        command = [gradle, f":services:{module}:test"]
        for test in tests:
            command.extend(["--tests", test])
        # Each invocation selects a handful of tests from a larger module. The
        # module-wide JaCoCo gate is enforced by make ci; applying it here would
        # fail before the named recovery assertions run because unselected tests
        # are necessarily uncovered.
        command.extend(
            ["-DTESTCONTAINERS_ENABLED=true", "--no-daemon", "-x", "jacocoTestCoverageVerification"]
        )
        print("running:", " ".join(command), flush=True)
        subprocess.run(
            command,
            cwd=target_root,
            check=True,
            env={**os.environ, "TESTCONTAINERS_ENABLED": "true"},
        )
    print(f"recovery evidence run passed: {sum(len(tests) for tests in grouped.values())} named tests")


if __name__ == "__main__":
    main()
