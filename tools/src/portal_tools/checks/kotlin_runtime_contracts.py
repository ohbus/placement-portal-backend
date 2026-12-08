"""Static Kotlin runtime gates for contract, safety, and coroutine boundaries."""

from __future__ import annotations

import re
import sys
from pathlib import Path

FORBIDDEN_PRODUCTION = re.compile(r"\b(?:runBlocking|GlobalScope|CoroutineScope\s*\()")
PACKAGE = re.compile(
    r"^package\s+com\.subhrodip\.placementportal(?:\.[A-Za-z0-9_]+)+\s*$",
    re.MULTILINE,
)
FORBIDDEN_TELEMETRY = re.compile(
    r"(?:logger|log|LOG|meter|counter|timer)\s*\.[A-Za-z]+\([^)]*"
    r"(?:password|secret|documentBytes|document_bytes|sqlText|sql_text)[^)]*\)",
    re.IGNORECASE,
)
NON_UNIT_MAIN = re.compile(r"=\s*Micronaut\.run\b")


def kotlin_files(root: Path) -> list[Path]:
    source_roots = [root / "services", root / "libs", root / "infra/migration-runner"]
    return [path for src_root in source_roots if src_root.is_dir() for path in src_root.rglob("*.kt")]


def main(root: Path | None = None) -> int:
    target_root = (
        root
        if root is not None
        else (Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parents[4])
    )
    files = kotlin_files(target_root)
    if not files:
        raise SystemExit("no Kotlin runtime sources found")
    errors: list[str] = []
    for path in files:
        text = path.read_text(encoding="utf-8")
        relative = path.relative_to(target_root)
        if not PACKAGE.search(text):
            errors.append(f"missing approved package declaration: {relative}")
        if "/src/main/" in str(relative):
            match = FORBIDDEN_PRODUCTION.search(text)
            if match:
                errors.append(
                    f"unstructured coroutine boundary {match.group(0)!r}: {relative}"
                )
        if FORBIDDEN_TELEMETRY.search(text):
            errors.append(f"forbidden sensitive telemetry argument: {relative}")
        if (
            relative.parts[0] == "services"
            and path.name == "Application.kt"
            and NON_UNIT_MAIN.search(text)
        ):
            errors.append(
                f"Application.main must return Unit (use block body, not '= Micronaut.run'): "
                f"{relative}"
            )
    if errors:
        raise SystemExit("\n".join(errors))
    print(f"kotlin runtime contract checks passed: {len(files)} Kotlin files")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
