"""Fail-closed runtime failure and idempotency guards for the admin frontend."""

from __future__ import annotations

import sys
from pathlib import Path

REQUIRED_DEPENDENCY_MARKERS: tuple[str, ...] = (
    "Promise.allSettled",
    "?? 'UNAVAILABLE'",
    "failed checks remain fail-closed",
)
REQUIRED_MFA_MARKERS: tuple[str, ...] = (
    "mfaAssurance",
    "mfaReady",
    '[disabled]="!mfaReady()"',
    "recent MFA is required",
)


def check_runtime(frontend_dir: Path | None = None) -> None:
    """Verify runtime fail-closed guards, MFA gating, and idempotent transport."""
    resolved_frontend = (frontend_dir or Path.cwd()).resolve()
    source = (resolved_frontend / "src/main.ts").read_text(encoding="utf-8")
    client = (resolved_frontend / "src/control-plane-client.ts").read_text(encoding="utf-8")
    generated = (resolved_frontend / "src/generated/admin-api.ts").read_text(encoding="utf-8")

    for marker in REQUIRED_DEPENDENCY_MARKERS:
        if marker not in source:
            raise ValueError(f"admin runtime guard is missing {marker}")

    for marker in REQUIRED_MFA_MARKERS:
        if marker not in source:
            raise ValueError(f"admin runtime guard is missing MFA fail-closed marker {marker}")

    if "this.loaded.set(results.every" not in source:
        raise ValueError(
            "admin runtime guard must distinguish fully live scope from degraded dependencies"
        )

    if "Idempotency-Key" not in generated or "credentials: 'include'" not in client:
        raise ValueError("admin runtime guard lost authenticated idempotent transport")


def main() -> int:
    """CLI entrypoint for `python -m portal_tools.frontend.check_runtime`."""
    try:
        check_runtime()
    except (OSError, ValueError) as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 1
    print("admin runtime failure and idempotency guards passed")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
