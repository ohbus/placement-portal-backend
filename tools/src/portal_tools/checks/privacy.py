"""Port of scripts/verify-privacy.sh."""

from __future__ import annotations

from pathlib import Path

from portal_tools.checks._common import default_repo_root, load_json_strict, load_yaml_strict

REQUIRED_INVENTORY_FIELDS = (
    "requiredWorkflowFields:",
    "owners:",
    "telemetry:",
    "prohibited:",
)

REQUIRED_OWNERS = (
    "admissions-student-service",
    "academics-attendance-service",
    "finance-service",
    "assessment-result-service",
    "communication-service",
    "document-service",
    "analytics-service",
    "platform-access-service",
    "gateway-service",
    "audit-service",
)


def run(repo_root: Path) -> None:
    """Validate privacy contracts, inventory, and acceptance fixtures."""
    privacy_dir = repo_root / "contracts/privacy"
    if not privacy_dir.is_dir():
        raise SystemExit(f"missing privacy contract directory: {privacy_dir}")

    for json_path in sorted(privacy_dir.rglob("*.json")):
        load_json_strict(json_path)

    policies_doc = load_yaml_strict(privacy_dir / "policies.yaml")
    inventory_path = privacy_dir / "data-inventory.yaml"
    inventory_doc = load_yaml_strict(inventory_path)
    load_yaml_strict(privacy_dir / "installations.yaml")
    load_yaml_strict(privacy_dir / "hooks.yaml")
    load_yaml_strict(privacy_dir / "subprocessors.yaml")

    policies = {p["id"]: p for p in policies_doc["policies"]}
    for owner in inventory_doc["owners"]:
        policy_id = owner["policy"]
        if policy_id not in policies:
            raise SystemExit(f"unknown privacy policy {policy_id!r}")
        policy = policies[policy_id]
        if owner["service"] not in policy["owners"]:
            raise SystemExit(f"policy owner mismatch for {owner['service']}")

    inventory_text = inventory_path.read_text(encoding="utf-8")
    for field in REQUIRED_INVENTORY_FIELDS:
        if field not in inventory_text:
            raise SystemExit(f"privacy inventory missing {field}")
    for service_owner in REQUIRED_OWNERS:
        if f"service: {service_owner}" not in inventory_text:
            raise SystemExit(f"privacy inventory missing {service_owner}")

    acceptance = load_json_strict(repo_root / "contracts/fixtures/privacy-acceptance.json")
    if (
        not acceptance.get("synthetic")
        or len(acceptance.get("scenarios", [])) < 10
        or not acceptance.get("expected", {}).get("auditTombstones")
        or acceptance.get("expected", {}).get("regulatorEndpoint")
    ):
        raise SystemExit("privacy-acceptance fixture failed validation")

    print("privacy contract checks passed")


def main(argv: list[str] | None = None) -> int:
    _ = argv
    run(default_repo_root())
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
