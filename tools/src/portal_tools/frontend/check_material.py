"""Fail-closed Material UI, accessibility, and contract checks for the admin frontend."""

from __future__ import annotations

import json
import re
import sys
from pathlib import Path

from portal_tools.frontend.generate_client import render_admin_client

REQUIRED_MATERIAL_MODULES: tuple[str, ...] = (
    "MatButtonModule",
    "MatCardModule",
    "MatFormFieldModule",
    "MatInputModule",
    "MatToolbarModule",
)
REQUIRED_MATERIAL_SELECTORS: tuple[str, ...] = (
    "mat-toolbar",
    "mat-form-field",
    "mat-card",
    "mat-flat-button",
)
REQUIRED_ACCESSIBILITY_MARKERS: tuple[str, ...] = (
    "aria-labelledby",
    'role="status"',
    'role="alert"',
    'type="button"',
)
REQUIRED_MFA_MARKERS: tuple[str, ...] = (
    "MFA required",
    '[disabled]="!mfaReady()"',
)
REQUIRED_CLIENT_MARKERS: tuple[str, ...] = (
    "credentials: 'include'",
    "X-Access-Reason",
    "Idempotency-Key",
)
REQUIRED_AUDIT_MARKERS: tuple[str, ...] = (
    "AuditQuery",
    "Object.entries(query)",
    "nextCursor",
)

_FORBIDDEN_ROUTE_RE = re.compile(r"(/students|/applications|/faculty|/academic)")


def check_material(
    frontend_dir: Path | None = None,
    contract_path: Path | None = None,
) -> None:
    """Verify generated client freshness, Material usage, accessibility, and route bounds."""
    resolved_frontend = (frontend_dir or Path.cwd()).resolve()
    if contract_path is not None:
        resolved_contract = contract_path.resolve()
    else:
        if len(resolved_frontend.parents) < 3:
            raise ValueError(
                f"cannot infer OpenAPI contract path from shallow directory: {resolved_frontend}"
            )
        resolved_contract = resolved_frontend.parents[2] / "contracts/openapi/v1/openapi.yaml"

    source = (resolved_frontend / "src/main.ts").read_text(encoding="utf-8")
    client = (resolved_frontend / "src/control-plane-client.ts").read_text(encoding="utf-8")
    generated = (resolved_frontend / "src/generated/admin-api.ts").read_text(encoding="utf-8")
    contract_bytes = resolved_contract.read_bytes()
    package_json = json.loads((resolved_frontend / "package.json").read_text(encoding="utf-8"))

    rendered, _ = render_admin_client(contract_bytes)
    if generated != rendered:
        raise ValueError("generated admin client is stale; run npm run generate:client")

    for name in REQUIRED_MATERIAL_MODULES:
        if f"import {{ {name} }}" not in source or name not in source:
            raise ValueError(f"admin UI must use Angular Material component {name}")

    dependencies = package_json.get("dependencies")
    if not isinstance(dependencies, dict) or not dependencies.get("@angular/material"):
        raise ValueError("admin UI must declare @angular/material")

    for selector in REQUIRED_MATERIAL_SELECTORS:
        if selector not in source:
            raise ValueError(f"admin UI is missing Material selector {selector}")

    for marker in REQUIRED_ACCESSIBILITY_MARKERS:
        if marker not in source:
            raise ValueError(f"admin UI is missing accessibility marker {marker}")

    for marker in REQUIRED_MFA_MARKERS:
        if marker not in source:
            raise ValueError(f"admin UI is missing MFA-sensitive control marker {marker}")

    combined = source + client + generated
    if _FORBIDDEN_ROUTE_RE.search(combined):
        raise ValueError("admin UI contains a business mutation route")

    client_and_generated = client + generated
    for marker in REQUIRED_CLIENT_MARKERS:
        if marker not in client_and_generated:
            raise ValueError(f"admin client is missing {marker}")

    for marker in REQUIRED_AUDIT_MARKERS:
        if marker not in client_and_generated:
            raise ValueError(f"admin client is missing bounded audit filtering: {marker}")


def main() -> int:
    """CLI entrypoint for `python -m portal_tools.frontend.check_material`."""
    try:
        check_material()
    except (OSError, ValueError, json.JSONDecodeError) as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 1
    print("admin Material component constraints passed")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
