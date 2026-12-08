"""Shared helpers for repository validation checks."""

from __future__ import annotations

import json
from collections.abc import Hashable
from pathlib import Path
from typing import Any

import yaml
from yaml.composer import ComposerError
from yaml.constructor import ConstructorError


class StrictSafeLoader(yaml.SafeLoader):
    """PyYAML SafeLoader that rejects duplicate mapping keys and YAML aliases."""

    def compose_node(self, parent: yaml.Node | None, index: Any) -> yaml.Node:
        if self.check_event(yaml.AliasEvent):
            event = self.peek_event()
            raise ComposerError(
                None,
                None,
                "YAML aliases are not allowed",
                event.start_mark,
            )
        return super().compose_node(parent, index)

    def construct_mapping(self, node: yaml.MappingNode, deep: bool = False) -> dict[Any, Any]:
        mapping: dict[Any, Any] = {}
        for key_node, value_node in node.value:
            key = self.construct_object(key_node, deep=deep)
            if not isinstance(key, Hashable):
                raise ConstructorError(
                    "while constructing a mapping",
                    node.start_mark,
                    "found unhashable key",
                    key_node.start_mark,
                )
            if key in mapping:
                raise ConstructorError(
                    "while constructing a mapping",
                    node.start_mark,
                    f"found duplicate key {key!r}",
                    key_node.start_mark,
                )
            mapping[key] = self.construct_object(value_node, deep=deep)
        return mapping


def default_repo_root() -> Path:
    """Return the repository root inferred from this package location."""
    return Path(__file__).resolve().parents[4]


def load_yaml_strict(path: Path) -> Any:
    """Load YAML using StrictSafeLoader, exiting non-zero on missing or invalid input."""
    if not path.is_file():
        raise SystemExit(f"missing YAML file: {path}")
    try:
        return yaml.load(path.read_text(encoding="utf-8"), Loader=StrictSafeLoader)
    except yaml.YAMLError as exc:
        raise SystemExit(f"invalid YAML in {path}: {exc}") from exc


def load_json_strict(path: Path) -> Any:
    """Load JSON, exiting non-zero on missing or invalid input."""
    if not path.is_file():
        raise SystemExit(f"missing JSON file: {path}")
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except json.JSONDecodeError as exc:
        raise SystemExit(f"invalid JSON in {path}: {exc}") from exc


def dig(obj: Any, *keys: str | int) -> Any:
    """Safely traverse nested dicts/lists, returning None if any step is missing."""
    current = obj
    for key in keys:
        if (isinstance(key, int) and isinstance(current, list) and 0 <= key < len(current)) or (
            isinstance(key, str) and isinstance(current, dict) and key in current
        ):
            current = current[key]
        else:
            return None
    return current
