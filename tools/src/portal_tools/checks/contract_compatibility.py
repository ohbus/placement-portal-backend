"""Internal helper for ``make contracts``: check additive, versioned metadata."""

from __future__ import annotations

import json
import sys
from pathlib import Path


def main(root: Path) -> None:
    schemas = list((root / "json-schema").rglob("*.schema.json"))
    if not schemas:
        raise SystemExit("no JSON Schema contracts found")
    for path in schemas:
        data = json.loads(path.read_text(encoding="utf-8"))
        if "/v1/" not in data.get("$id", "") or not data.get("required"):
            raise SystemExit(f"unversioned or empty contract: {path}")
    for path in (root / "asyncapi").rglob("*.yaml"):
        text = path.read_text(encoding="utf-8")
        if "asyncapi: 3.0.0" not in text or "v1" not in text:
            raise SystemExit(f"AsyncAPI compatibility metadata missing: {path}")
    for path in (root / "openapi").rglob("*.yaml"):
        text = path.read_text(encoding="utf-8")
        if "openapi: 3.1.0" not in text or "servers:" not in text:
            raise SystemExit(f"OpenAPI compatibility metadata missing: {path}")
    print("contract compatibility checks passed")


if __name__ == "__main__":
    default_root = Path(__file__).resolve().parents[4] / "contracts"
    main(Path(sys.argv[1]) if len(sys.argv) > 1 else default_root)
