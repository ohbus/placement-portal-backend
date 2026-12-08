"""Port of scripts/check-package-references.rb."""

from __future__ import annotations

import re
import sys
from pathlib import Path

from portal_tools.checks._common import default_repo_root

FQN_RE = re.compile(
    r"(?<![A-Za-z0-9_])(?:java|com|org|io|javax|jakarta|net|sun)"
    r"\.[A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)+"
)
PACKAGE_OR_IMPORT_RE = re.compile(r"^\s*(?:package|import)\b")


def run(repo_root: Path) -> int:
    """Verify Java and Kotlin files do not use inline fully-qualified package references."""
    source_files: list[Path] = []
    for base in ("services", "libs"):
        base_dir = repo_root / base
        if base_dir.is_dir():
            for ext in ("*.java", "*.kt"):
                source_files.extend(base_dir.rglob(ext))

    violations: list[str] = []
    for path in sorted(set(source_files)):
        text = path.read_text(encoding="utf-8")
        for number, line in enumerate(text.splitlines(), start=1):
            if PACKAGE_OR_IMPORT_RE.match(line):
                continue
            for match in FQN_RE.findall(line):
                violations.append(f"{path}:{number}: {match}")

    if not violations:
        print("package reference checks passed")
        return 0

    print("fully qualified package references found; use imports instead:", file=sys.stderr)
    print("\n".join(violations), file=sys.stderr)
    return 1


def main(argv: list[str] | None = None) -> int:
    _ = argv
    return run(default_repo_root())


if __name__ == "__main__":
    raise SystemExit(main())
