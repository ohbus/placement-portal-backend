"""Validate the bounded, synthetic end-to-end journey evidence fixture."""

from __future__ import annotations

import json
import re
import sys
from pathlib import Path
from typing import NoReturn

UUID = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
FORBIDDEN = re.compile(
    r"email|phone|aadhaar|apaar|password|secret|raw|document[-_ ]?content",
    re.IGNORECASE,
)
EXPECTED_STAGES = [
    "application",
    "enrolment",
    "registration",
    "attendance",
    "fee",
    "assessment",
    "result",
    "transcript",
]


def fail(message: str) -> NoReturn:
    raise SystemExit(f"synthetic journey check failed: {message}")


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
    path = root / "fixtures" / "synthetic-journey.json"
    fixture = json.loads(path.read_text(encoding="utf-8"))
    if (
        fixture.get("synthetic") is not True
        or fixture.get("expected", {}).get("syntheticOnly") is not True
    ):
        fail("fixture must be explicitly synthetic")
    if not UUID.fullmatch(fixture.get("institutionId", "")) or not UUID.fullmatch(
        fixture.get("studentId", "")
    ):
        fail("institution and student identifiers must be UUIDs")
    stages = fixture.get("stages", [])
    if [stage.get("name") for stage in stages] != EXPECTED_STAGES:
        fail("journey stages are not in the required order")
    ids: set[str] = set()
    controllers = {
        "admissions-student-service": (
            "services/admissions-student-service/src/main/java/com/subhrodip/"
            "placementportal/admissions/AdmissionController.java"
        ),
        "academics-attendance-service": (
            "services/academics-attendance-service/src/main/java/com/subhrodip/"
            "placementportal/academics/AcademicController.java"
        ),
        "finance-service": (
            "services/finance-service/src/main/java/com/subhrodip/"
            "placementportal/finance/FinanceController.java"
        ),
        "assessment-result-service": (
            "services/assessment-result-service/src/main/java/com/subhrodip/"
            "placementportal/assessment/AssessmentController.java"
        ),
    }
    for stage in stages:
        if stage.get("service") not in controllers:
            fail(f"unsupported owner for {stage.get('name')}")
        if not UUID.fullmatch(stage.get("id", "")) or stage["id"] in ids:
            fail(f"stage id is missing or duplicated: {stage.get('name')}")
        ids.add(stage["id"])
        evidence = stage.get("evidence", "").split("#", 1)
        evidence_path = resolve_source_path(root.parent, evidence[0]) if len(evidence) == 2 else None
        if evidence_path is None:
            fail(f"missing evidence file for {stage.get('name')}")
        if evidence[1] not in evidence_path.read_text(encoding="utf-8"):
            fail(f"missing named evidence for {stage.get('name')}")
        endpoint = stage.get("endpoint", "")
        controller_path = resolve_source_path(root.parent, controllers[stage["service"]])
        if controller_path is None:
            fail(f"missing controller source for {stage['service']}")
        source = controller_path.read_text(encoding="utf-8")
        method, route = endpoint.split(" ", 1)
        base_match = re.search(r'@Controller\("([^"]+)"\)', source)
        if not base_match:
            fail(f"controller base route is missing for {stage['service']}")
        base = base_match.group(1).rstrip("/")
        route = route.removeprefix(base)
        if f'@{method.title()}("{route}")' not in source:
            fail(f"endpoint is not declared by its owner: {endpoint}")
    for assertion in fixture.get("securityAssertions", []):
        evidence = assertion.get("evidence", "").split("#", 1)
        evidence_path = resolve_source_path(root.parent, evidence[0])
        if evidence_path is None:
            fail(f"missing security evidence for {assertion.get('name')}")
        if len(evidence) == 2 and evidence[1] not in evidence_path.read_text(encoding="utf-8"):
            fail(f"missing named security evidence for {assertion.get('name')}")
    encoded = json.dumps(fixture, sort_keys=True)
    if FORBIDDEN.search(encoded):
        fail("fixture contains a prohibited personal-data or secret field")
    boundary = fixture.get("runtimeBoundary", {})
    if boundary.get("gatewayDomainJourney") != "not-claimed" or not fixture["expected"].get(
        "noGatewayDomainClaim"
    ):
        fail("fixture must not claim unsupported gateway domain routing")
    print(
        "synthetic journey fixture passed: eight ordered service-owned stages "
        "and bounded security evidence"
    )


if __name__ == "__main__":
    default_root = Path(__file__).resolve().parents[4] / "contracts"
    main(Path(sys.argv[1]) if len(sys.argv) > 1 else default_root)
