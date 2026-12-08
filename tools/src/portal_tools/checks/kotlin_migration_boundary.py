"""Freeze and verify the Java-to-Kotlin migration boundary."""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
from collections import Counter
from pathlib import Path
from typing import NoReturn

ANNOTATIONS = (
    "Controller",
    "KafkaListener",
    "Singleton",
    "Factory",
    "Client",
    "EventListener",
    "Scheduled",
    "Filter",
    "Introspected",
    "Serdeable",
)
SCAN_ROOTS = ("services", "libs", "infra/docker", "infra/migration-runner/src")


def files(root: Path, suffix: str) -> list[Path]:
    result: list[Path] = []
    for relative_root in SCAN_ROOTS:
        candidate = root / relative_root
        if candidate.exists():
            for path in candidate.rglob(f"*{suffix}"):
                if not path.is_file():
                    continue
                relative = path.relative_to(root).as_posix()
                source_tree = relative.startswith(("services/", "libs/"))
                source_file = "/src/main/" in f"/{relative}/" or "/src/test/" in f"/{relative}/"
                if source_tree and not source_file:
                    continue
                result.append(path)
    return sorted(set(result))


def source_counts(root: Path) -> dict[str, int]:
    counts: Counter[str] = Counter()
    for path in files(root, ".java"):
        relative = path.relative_to(root).as_posix()
        parts = relative.split("/")
        key = "infra/docker" if parts[0] == "infra" else "/".join(parts[:2])
        source_set = (
            "src/main"
            if "/src/main/" in f"/{relative}/"
            else "src/test"
            if "/src/test/" in f"/{relative}/"
            else "other"
        )
        counts[f"{key}:{source_set}"] += 1
    return dict(sorted(counts.items()))


def annotation_counts(root: Path) -> dict[str, int]:
    counts: Counter[str] = Counter()
    pattern = re.compile(r"^\s*@(" + "|".join(ANNOTATIONS) + r")\b")
    for path in files(root, ".java"):
        for line in path.read_text(encoding="utf-8").splitlines():
            match = pattern.match(line)
            if match:
                counts[match.group(1)] += 1
    return dict(sorted(counts.items()))


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def inventory(root: Path) -> dict[str, object]:
    fixture_root = root / "contracts/fixtures"
    native = {}
    for path in sorted((root / "services").rglob("src/main/resources/META-INF/native-image/*")):
        if path.is_file():
            native[path.relative_to(root).as_posix()] = sha256(path)
    gradle_modules = sorted(
        path.relative_to(root).as_posix()
        for path in list((root / "services").glob("*/build.gradle.kts"))
        + list((root / "libs").glob("*/build.gradle.kts"))
    )
    fixtures = {
        path.relative_to(root).as_posix(): sha256(path)
        for path in sorted(fixture_root.iterdir())
        if path.is_file()
    }
    return {
        "sourceCounts": source_counts(root),
        "annotationCounts": annotation_counts(root),
        "coverageThresholds": {"line": 0.95, "branch": 0.90, "criticalBranch": 1.00},
        "nativeMetadata": native,
        "gradleModules": gradle_modules,
        "fixtures": fixtures,
    }


def fail(message: str) -> NoReturn:
    print(f"kotlin migration boundary failed: {message}", file=sys.stderr)
    raise SystemExit(1)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--mode", choices=("baseline", "strict"), required=True)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[4])
    args = parser.parse_args(argv)
    root = args.root.resolve()

    java = files(root, ".java")
    if args.mode == "strict":
        if java:
            fail(
                "strict mode found Java source: "
                + ", ".join(path.relative_to(root).as_posix() for path in java)
            )
        print("kotlin migration strict source closure passed: no in-scope Java source")
        return 0

    baseline_path = root / "contracts/baselines/kotlin-migration-baseline.json"
    if not baseline_path.is_file():
        fail(f"missing baseline inventory: {baseline_path}")
    expected = json.loads(baseline_path.read_text(encoding="utf-8"))
    actual = inventory(root)
    if actual != expected:
        differences = [
            key
            for key in sorted(set(actual) | set(expected))
            if actual.get(key) != expected.get(key)
        ]
        fail("baseline drift in " + ", ".join(differences))
    print(
        f"kotlin migration baseline passed: {len(java)} Java files "
        f"and {len(actual['fixtures'])} frozen fixtures"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
