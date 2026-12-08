#!/usr/bin/env python3
"""Static Kotlin runtime gates for contract, safety, and coroutine boundaries."""

from __future__ import annotations

import re
import sys
from pathlib import Path


ROOT = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parents[1]
SOURCE_ROOTS = [ROOT / "services", ROOT / "libs", ROOT / "infra/migration-runner"]
FORBIDDEN_PRODUCTION = re.compile(r"\b(?:runBlocking|GlobalScope|CoroutineScope\s*\()")
PACKAGE = re.compile(r"^package\s+com\.subhrodip\.placementportal(?:\.[A-Za-z0-9_]+)+\s*$", re.MULTILINE)
FORBIDDEN_TELEMETRY = re.compile(
    r"(?:logger|log|LOG|meter|counter|timer)\s*\.[A-Za-z]+\([^)]*(?:password|secret|documentBytes|document_bytes|sqlText|sql_text)[^)]*\)",
    re.IGNORECASE,
)
NON_UNIT_MAIN = re.compile(r"=\s*Micronaut\.run\b")


def kotlin_files() -> list[Path]:
    return [path for root in SOURCE_ROOTS if root.is_dir() for path in root.rglob("*.kt")]


def main() -> int:
    files = kotlin_files()
    if not files:
        raise SystemExit("no Kotlin runtime sources found")
    errors: list[str] = []
    for path in files:
        text = path.read_text()
        relative = path.relative_to(ROOT)
        if not PACKAGE.search(text):
            errors.append(f"missing approved package declaration: {relative}")
        if "/src/main/" in str(relative):
            match = FORBIDDEN_PRODUCTION.search(text)
            if match:
                errors.append(f"unstructured coroutine boundary {match.group(0)!r}: {relative}")
        if FORBIDDEN_TELEMETRY.search(text):
            errors.append(f"forbidden sensitive telemetry argument: {relative}")
        if relative.parts[0] == "services" and path.name == "Application.kt" and NON_UNIT_MAIN.search(text):
            errors.append(f"Application.main must return Unit (use block body, not '= Micronaut.run'): {relative}")
    if errors:
        raise SystemExit("\n".join(errors))
    print(f"kotlin runtime contract checks passed: {len(files)} Kotlin files")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
