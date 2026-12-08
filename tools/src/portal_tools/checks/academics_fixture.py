"""Validate the synthetic university/college academic aggregate fixture."""

from __future__ import annotations

import json
import re
import sys
from pathlib import Path
from typing import NoReturn

UUID = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
FORBIDDEN = re.compile(
    r"email|phone|aadhaar|apaar|password|secret|token|document[-_ ]?content",
    re.IGNORECASE,
)
EXPECTED_AGGREGATES = [
    "academic-year",
    "term",
    "programme",
    "curriculum",
    "course",
    "offering",
    "registration",
    "attendance-session",
    "attendance-mark",
]
EXPECTED_EVENTS = [
    "academic.year.created",
    "academic.term.created",
    "academic.programme.created",
    "academic.curriculum.created",
    "academic.course.created",
    "academic.offering.created",
    "academic.registration.created",
    "attendance.session.created",
    "attendance.marked",
]


def fail(message: str) -> NoReturn:
    raise SystemExit(f"academics fixture check failed: {message}")


def resolve_source_path(repo_root: Path, rel_path: str) -> Path | None:
    if not rel_path:
        return None
    candidates = [repo_root / rel_path]
    if rel_path.endswith(".java"):
        candidates.append(repo_root / (rel_path.removesuffix(".java") + ".kt"))
        for java_dir, kotlin_dir in (
            ("/src/main/java/", "/src/main/kotlin/"),
            ("/src/test/java/", "/src/test/kotlin/"),
        ):
            if java_dir in rel_path:
                candidates.append(
                    repo_root
                    / (rel_path.replace(java_dir, kotlin_dir).removesuffix(".java") + ".kt")
                )
    return next((candidate for candidate in candidates if candidate.is_file()), None)


def main(root: Path) -> None:
    fixture_path = root / "fixtures" / "academics-setup.json"
    fixture = json.loads(fixture_path.read_text(encoding="utf-8"))
    if (
        fixture.get("synthetic") is not True
        or fixture.get("expected", {}).get("syntheticOnly") is not True
    ):
        fail("fixture must be explicitly synthetic")

    awarding = fixture.get("awardingInstitution", {})
    awarding_id = awarding.get("id", "")
    if awarding.get("type") != "UNIVERSITY" or not UUID.fullmatch(awarding_id):
        fail("awarding institution must be a synthetic university UUID")

    colleges = fixture.get("colleges", [])
    college_ids = [college.get("id") for college in colleges]
    if len(colleges) != 2 or len(set(college_ids)) != 2:
        fail("fixture must contain two distinct colleges")
    for college in colleges:
        if college.get("type") != "COLLEGE" or not UUID.fullmatch(college.get("id", "")):
            fail("college identifiers and types are invalid")
        if college.get("awardingInstitutionId") != awarding_id:
            fail("college is outside the awarding institution scope")

    commands = fixture.get("commands", [])
    if [command.get("sequence") for command in commands] != list(range(1, len(commands) + 1)):
        fail("command sequence is not contiguous")
    if [command.get("aggregate") for command in commands] != EXPECTED_AGGREGATES:
        fail("academic aggregate order is invalid")
    if any(not command.get("name") for command in commands):
        fail("every ordered command needs a name")

    events = fixture.get("eventOrdering", [])
    if [event.get("sequence") for event in events] != list(range(1, len(events) + 1)):
        fail("event sequence is not contiguous")
    if [event.get("type") for event in events] != EXPECTED_EVENTS:
        fail("academic event ordering is invalid")
    if [event.get("afterAggregate") for event in events] != EXPECTED_AGGREGATES:
        fail("events do not follow aggregate command order")

    expected_scope = {
        "inactive-curriculum",
        "cross-institution-curriculum",
        "cross-institution-registration",
    }
    assertions = fixture.get("scopeAssertions", [])
    if {assertion.get("name") for assertion in assertions} != expected_scope:
        fail("institution-scope assertions are incomplete")
    if any(not assertion.get("expected") for assertion in assertions):
        fail("scope assertions need expected problem codes")

    for reference in fixture.get("evidence", []):
        path, separator, symbol = reference.partition("#")
        evidence_path = resolve_source_path(root.parent, path)
        if (
            not separator
            or evidence_path is None
            or symbol not in evidence_path.read_text(encoding="utf-8")
        ):
            fail(f"missing named evidence: {reference}")

    if FORBIDDEN.search(json.dumps(fixture, sort_keys=True)):
        fail("fixture contains a prohibited personal-data or secret field")
    expected = fixture.get("expected", {})
    if (
        not expected.get("aggregateOrder")
        or not expected.get("eventOrder")
        or not expected.get("institutionScope")
        or not expected.get("universityWithTwoColleges")
    ):
        fail("fixture expectations are incomplete")
    print(
        "academics fixture passed: university, two colleges, ordered aggregates/events, "
        "and scope assertions"
    )


if __name__ == "__main__":
    default_root = Path(__file__).resolve().parents[4] / "contracts"
    main(Path(sys.argv[1]) if len(sys.argv) > 1 else default_root)
