"""Validate that every requested recovery class has executable named evidence."""

from __future__ import annotations

import json
import sys
from pathlib import Path
from typing import NoReturn


def fail(message: str) -> NoReturn:
    raise SystemExit(f"recovery evidence check failed: {message}")


def resolve_evidence_path(repo_root: Path, source: str) -> Path:
    source_path = repo_root / source
    if not source_path.is_file() and "/src/test/java/" in source and source.endswith(".java"):
        return repo_root / (
            source.replace("/src/test/java/", "/src/test/kotlin/").removesuffix(".java") + ".kt"
        )
    return source_path


def main(root: Path) -> None:
    path = root / "fixtures" / "recovery-evidence.json"
    fixture = json.loads(path.read_text(encoding="utf-8"))
    if fixture.get("synthetic") is not True:
        fail("fixture must be explicitly synthetic")
    expected = fixture.get("expected", {})
    if expected != {
        "boundedRecovery": True,
        "noDuplicateBusinessState": True,
        "syntheticOnly": True,
    }:
        fail("expected recovery guarantees are incomplete")
    scenarios = fixture.get("scenarios", [])
    if len(scenarios) != 6 or {scenario.get("name") for scenario in scenarios} != {
        "kafka-and-consumer-restart",
        "duplicate-commands-and-events",
        "poisoned-messages-and-authorized-replay",
        "database-and-object-storage-failure",
        "clamav-mailpit-and-local-payment",
        "stale-projection-recovery",
    }:
        fail("recovery scenario catalog is incomplete")
    for scenario in scenarios:
        evidence = scenario.get("evidence", [])
        if not evidence:
            fail(f"scenario has no evidence: {scenario.get('name')}")
        for reference in evidence:
            source, separator, method = reference.partition("#")
            if not separator or not method:
                fail(f"evidence must name a test method: {reference}")
            source_path = resolve_evidence_path(root.parent, source)
            if not source_path.is_file():
                fail(f"missing evidence file: {source}")
            if method not in source_path.read_text(encoding="utf-8"):
                fail(f"missing named evidence method: {reference}")
    print("recovery evidence fixture passed: six bounded failure classes")


if __name__ == "__main__":
    default_root = Path(__file__).resolve().parents[4] / "contracts"
    main(Path(sys.argv[1]) if len(sys.argv) > 1 else default_root)
