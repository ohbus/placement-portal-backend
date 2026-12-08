"""Port of scripts/verify-domain-docs.sh."""

from __future__ import annotations

import re
from pathlib import Path

from portal_tools.checks._common import default_repo_root

REQUIRED_FILES = (
    "services/communication-service/README.md",
    "services/audit-service/README.md",
    "services/analytics-service/README.md",
    "contracts/audit/catalog.yaml",
    "contracts/kpi/catalog.yaml",
    "contracts/authorization/matrix.yaml",
    "contracts/openapi/v1/openapi.yaml",
    "contracts/privacy/v1/privacy-request.schema.json",
)

DOC_PATTERNS: dict[str, tuple[str, ...]] = {
    "services/communication-service/README.md": (
        r"notice.*replay",
        r"X-Access-Reason",
        r"PENDING.*SENT",
        r"contracts/authorization",
    ),
    "services/analytics-service/README.md": (
        r"contracts/kpi/catalog\.yaml",
        r"FRESH.*STALE.*NEVER",
        r"institution-scoped",
        r"MFA",
    ),
    "services/audit-service/README.md": (
        r"append-only",
        r"contracts/audit/catalog\.yaml",
        r"contracts/privacy/v1",
        r"X-Access-Reason",
        r"audit correlation",
    ),
}


def run(repo_root: Path) -> None:
    """Verify domain runbooks exist and reference versioned contracts."""
    for relative in REQUIRED_FILES:
        if not (repo_root / relative).is_file():
            raise SystemExit(f"missing documentation contract: {relative}")

    for relative, patterns in DOC_PATTERNS.items():
        text = (repo_root / relative).read_text(encoding="utf-8")
        for pattern in patterns:
            if not re.search(pattern, text, re.MULTILINE):
                raise SystemExit(f"missing documentation reference {pattern!r} in {relative}")

    print("domain documentation and contract references passed")


def main(argv: list[str] | None = None) -> int:
    _ = argv
    run(default_repo_root())
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
