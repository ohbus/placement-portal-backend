"""Port of scripts/verify-architecture.sh without requiring ripgrep."""

from __future__ import annotations

import re
import sys
from pathlib import Path

from portal_tools.checks._common import default_repo_root

PERSISTENCE_RE = re.compile(
    r"(jakarta\.persistence|javax\.persistence|org\.springframework\.data|"
    r"io\.micronaut\.data\.(?!connection\.)|@Entity|@Repository|"
    r"SELECT\s+.+\s+FROM|INSERT\s+INTO|UPDATE\s+.+\s+SET|DELETE\s+FROM)"
)
SERVICE_DEP_RE = re.compile(r"""project\(\s*['"]:services:""")


def _scan_files(paths: list[Path], pattern: re.Pattern[str]) -> list[str]:
    hits: list[str] = []
    for path in paths:
        text = path.read_text(encoding="utf-8")
        for number, line in enumerate(text.splitlines(), start=1):
            if pattern.search(line):
                hits.append(f"{path}:{number}:{line}")
    return hits


def run(repo_root: Path) -> int:
    """Verify service ownership boundaries in source and Gradle build files."""
    services_root = repo_root / "services"
    if not services_root.is_dir():
        raise SystemExit(f"missing services directory: {services_root}")

    source_files = sorted(
        {
            *services_root.rglob("*.java"),
            *services_root.rglob("*.kt"),
        }
    )
    persistence_hits = _scan_files(source_files, PERSISTENCE_RE)
    if persistence_hits:
        print("\n".join(persistence_hits), file=sys.stderr)
        print(
            "service ownership violation: persistence entities, repositories, or SQL must remain local",
            file=sys.stderr,
        )
        return 1

    gradle_files = sorted(services_root.rglob("build.gradle*"))
    dep_hits = _scan_files(gradle_files, SERVICE_DEP_RE)
    if dep_hits:
        print("\n".join(dep_hits), file=sys.stderr)
        print(
            "service ownership violation: services may not depend on another service module",
            file=sys.stderr,
        )
        return 1

    print("architecture checks passed")
    return 0


def main(argv: list[str] | None = None) -> int:
    _ = argv
    return run(default_repo_root())


if __name__ == "__main__":
    raise SystemExit(main())
