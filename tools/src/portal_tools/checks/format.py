"""Port of scripts/verify-format.sh without requiring ripgrep."""

from __future__ import annotations

import os
import re
import sys
from pathlib import Path

from portal_tools.checks._common import default_repo_root

TRAILING_WS_RE = re.compile(r"[ \t]+$")
SKIP_DIRS = frozenset(
    {
        ".git",
        ".gradle",
        "build",
        "node_modules",
        ".venv",
        ".ruff_cache",
        ".pytest_cache",
        "__pycache__",
        ".idea",
        "dist",
        "coverage",
        "out",
    }
)


def run(repo_root: Path) -> int:
    """Check repository text files for trailing whitespace."""
    hits: list[str] = []
    for dirpath, dirnames, filenames in os.walk(repo_root):
        dirnames[:] = [
            d for d in sorted(dirnames) if d not in SKIP_DIRS and not d.startswith(".")
        ]
        for filename in sorted(filenames):
            if filename == "gradle-wrapper.jar" or filename.endswith(".lock"):
                continue
            if filename.startswith("."):
                continue
            path = Path(dirpath) / filename
            try:
                data = path.read_bytes()
            except OSError:
                continue
            if b"\x00" in data:
                continue
            try:
                text = data.decode("utf-8")
            except UnicodeDecodeError:
                continue
            for number, raw_line in enumerate(text.split("\n"), start=1):
                line = raw_line.rstrip("\r")
                if TRAILING_WS_RE.search(line):
                    hits.append(f"{path}:{number}:{line}")

    if hits:
        print("\n".join(hits), file=sys.stderr)
        print("trailing whitespace found", file=sys.stderr)
        return 1

    print("format checks passed")
    return 0


def main(argv: list[str] | None = None) -> int:
    _ = argv
    return run(default_repo_root())


if __name__ == "__main__":
    raise SystemExit(main())
