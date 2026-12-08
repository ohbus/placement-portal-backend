"""Port of scripts/verify-contracts.sh."""

from __future__ import annotations

from pathlib import Path

from portal_tools.checks import (
    academics_fixture,
    contract_compatibility,
    contracts,
    domain_docs,
    error_catalog,
    ownership,
    recovery_evidence,
    synthetic_journey,
)
from portal_tools.checks._common import (
    default_repo_root,
    load_json_strict,
    load_yaml_strict,
)


def run(repo_root: Path) -> None:
    """Validate all JSON/YAML contracts and run contract verification suites."""
    contracts_dir = repo_root / "contracts"
    if not contracts_dir.is_dir():
        raise SystemExit(f"missing contracts directory: {contracts_dir}")

    for json_path in sorted(contracts_dir.rglob("*.json")):
        load_json_strict(json_path)

    for yaml_path in sorted(contracts_dir.rglob("*.yaml")):
        load_yaml_strict(yaml_path)

    contracts.main(contracts_dir)
    synthetic_journey.main(contracts_dir)
    academics_fixture.main(contracts_dir)
    recovery_evidence.main(contracts_dir)
    contract_compatibility.main(contracts_dir)

    ownership.run(contracts_dir)
    error_catalog.run(contracts_dir)
    domain_docs.run(repo_root)

    print("contract syntax checks passed")


def main(argv: list[str] | None = None) -> int:
    _ = argv
    run(default_repo_root())
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
