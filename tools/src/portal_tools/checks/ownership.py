"""Port of scripts/check-ownership.rb."""

from __future__ import annotations

import sys
from pathlib import Path

from portal_tools.checks._common import load_yaml_strict


def run(contracts_root: Path) -> None:
    """Validate service ownership, commands, and events contracts."""
    service_map = load_yaml_strict(contracts_root / "ownership/service-map.yaml")["services"]
    commands = load_yaml_strict(contracts_root / "ownership/commands.yaml")["commands"]
    events = load_yaml_strict(contracts_root / "ownership/events.yaml")["events"]
    known = set(service_map.keys())

    for service, definition in service_map.items():
        if not str((definition or {}).get("contract") or ""):
            raise SystemExit(f"{service} has no contract")

    for entry in [*commands, *events]:
        if "owner" not in entry:
            raise SystemExit("contract entry is missing owner")
        owner = entry["owner"]
        if owner not in known:
            raise SystemExit(f"unknown owner {owner}")
        if "path" in entry and not str(entry["path"]).startswith("/api/v1/"):
            raise SystemExit(f"unversioned command path {entry['path']}")

    if not commands:
        raise SystemExit("no command contracts")
    if not events:
        raise SystemExit("no event contracts")

    print("ownership, scope, and command/event contract checks passed")


def main(argv: list[str] | None = None) -> int:
    args = sys.argv[1:] if argv is None else argv
    if not args:
        raise SystemExit("usage: python -m portal_tools.checks.ownership <contracts-root>")
    run(Path(args[0]))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
