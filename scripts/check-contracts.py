#!/usr/bin/env python3
"""Internal helper for ``make contracts``: check syntax, refs, and synthetic fixtures."""
from __future__ import annotations

import json
import re
import sys
from pathlib import Path


UUID = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
FORBIDDEN = re.compile(r"(email|phone|aadhaar|apaar|roll[-_ ]?number|document[-_ ]?content|password|secret|token|raw[-_ ]?personal)", re.I)


def walk_refs(value):
    if isinstance(value, dict):
        if isinstance(value.get("$ref"), str):
            yield value["$ref"]
        for child in value.values():
            yield from walk_refs(child)
    elif isinstance(value, list):
        for child in value:
            yield from walk_refs(child)


def check_refs(root: Path) -> None:
    for path in root.rglob("*.json"):
        document = json.loads(path.read_text())
        for ref in walk_refs(document):
            target = ref.split("#", 1)[0]
            if target and not (path.parent / target).resolve().is_file():
                raise SystemExit(f"missing external reference: {path}: {ref}")
    for path in root.rglob("*.yaml"):
        for ref in re.findall(r"\$ref:\s*['\"]?([^'\"\s]+)", path.read_text()):
            target = ref.split("#", 1)[0]
            if target and not (path.parent / target).resolve().is_file():
                raise SystemExit(f"missing external reference: {path}: {ref}")


def check_schema(path: Path) -> None:
    document = json.loads(path.read_text())
    required = document.get("required", [])
    if not document.get("$schema") or not document.get("$id") or document.get("type") != "object":
        raise SystemExit(f"schema metadata is incomplete: {path}")
    if not required:
        raise SystemExit(f"schema has no required contract fields: {path}")
    properties = document.get("properties", {})
    missing = set(required) - set(properties)
    if missing:
        raise SystemExit(f"schema required fields are not declared: {path}: {sorted(missing)}")


def check_fixture(path: Path) -> None:
    document = json.loads(path.read_text())
    if document.get("synthetic") is not True:
        raise SystemExit(f"fixture is not explicitly synthetic: {path}")
    encoded = json.dumps(document)
    if FORBIDDEN.search(encoded):
        raise SystemExit(f"fixture contains prohibited personal data or credentials: {path}")
    if "expected" not in document:
        raise SystemExit(f"fixture has no expected assertions: {path}")
    if path.name == "mvp-acceptance.json":
        required = {"standaloneUniversity", "affiliatedNetwork", "security", "idempotency", "recovery", "publishedResult"}
        if not required.issubset(document):
            raise SystemExit(f"MVP fixture is incomplete: {sorted(required - set(document))}")
    if path.name == "duplicate-delivery.json":
        event = document["event"]
        if not UUID.match(event["eventId"]) or not UUID.match(event["aggregateId"]):
            raise SystemExit(f"duplicate fixture has invalid event identity: {path}")
    if path.name == "topology-events.json":
        check_topology_events(document, path)


def check_topology_events(document: dict, path: Path) -> None:
    expected_schema = "https://contracts.placementportal.local/json-schema/v1/topology-event.schema.json"
    required = {
        "specversion", "id", "type", "source", "time", "subject", "schemaVersion",
        "aggregateId", "institutionId", "actorId", "correlationId", "causationId",
        "datacontenttype", "dataschema", "data",
    }
    typed_fields = {
        "topology.institution.created": {"institutionId", "name", "type", "awardingInstitutionId", "active"},
        "topology.campus.created": {"campusId", "institutionId", "name", "active"},
        "topology.department.created": {"departmentId", "institutionId", "campusId", "name", "active"},
        "topology.relationship.created": {
            "relationshipId", "institutionId", "relatedInstitutionId", "relationshipType", "active",
        },
    }
    events = document.get("events", [])
    if len(events) != document.get("expected", {}).get("typedEvents") or len(events) != len(typed_fields):
        raise SystemExit(f"topology event fixture count is incomplete: {path}")
    for event in events:
        if set(event) != required or event["specversion"] != "1.0" or event["schemaVersion"] != "v1":
            raise SystemExit(f"topology event envelope is incomplete: {path}")
        if not UUID.match(event["id"]) or not UUID.match(event["aggregateId"]):
            raise SystemExit(f"topology event identity is invalid: {path}")
        if event["datacontenttype"] != "application/json" or event["dataschema"] != expected_schema:
            raise SystemExit(f"topology event schema metadata is invalid: {path}")
        event_type = event["type"]
        if event_type not in typed_fields or set(event["data"]) != typed_fields[event_type]:
            raise SystemExit(f"topology event data is not typed: {path}: {event_type}")


def main(root: Path) -> None:
    check_refs(root)
    for path in (root / "json-schema").rglob("*.json"):
        check_schema(path)
    for path in (root / "fixtures").glob("*.json"):
        check_fixture(path)
    openapi = (root / "openapi/v1/openapi.yaml").read_text()
    asyncapi = (root / "asyncapi/v1/asyncapi.yaml").read_text()
    if "openapi: 3.1.0" not in openapi or "url: /api/v1" not in openapi or "Problem" not in openapi:
        raise SystemExit("OpenAPI must be versioned under /api/v1 and declare Problem responses")
    if "asyncapi: 3.0.0" not in asyncapi or "deadLetter" not in asyncapi:
        raise SystemExit("AsyncAPI 3 contract or DLQ channel is missing")
    print("contract references, schemas, and synthetic fixtures passed")


if __name__ == "__main__":
    main(Path(sys.argv[1] if len(sys.argv) > 1 else "contracts"))
