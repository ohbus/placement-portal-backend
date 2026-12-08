"""Port of scripts/check-security-matrix.sh."""

from __future__ import annotations

from pathlib import Path

from portal_tools.checks._common import default_repo_root, load_json_strict

REQUIRED_PRIVACY_SCENARIOS = {
    "unverified-request-denied-without-disclosure",
    "cross-institution-request-denied-without-disclosure",
    "duplicate-request-and-operation-is-idempotent",
    "telemetry-excludes-prohibited-pii",
}

EVIDENCE: dict[str, tuple[str, ...]] = {
    "tools/src/portal_tools/delivery/stack_e2e.py": (
        "REASON_REQUIRED",
        "assert_domain_authentication_boundaries",
        "MFA_RECENT",
    ),
    "tools/src/portal_tools/checks/contracts.py": ("FORBIDDEN", "institution", "MFA"),
    "tools/src/portal_tools/delivery/telemetry.py": ("query_text", "forbidden", "piiFree"),
    "services/audit-service/src/test/java/com/subhrodip/placementportal/audit/AuditIngestionServiceTest.java": (
        "audit_events_append_only",
        "disable trigger",
    ),
    "services/audit-service/src/test/java/com/subhrodip/placementportal/audit/AuditAdminAuthorizationTest.java": (
        "MFA_STALE",
        "MFA_RECENT",
    ),
    "services/platform-access-service/src/test/java/com/subhrodip/placementportal/access/AuthorizationServiceBranchTest.java": (
        "INACTIVE_AUTHORITY",
        "stale",
    ),
    "services/audit-service/src/test/java/com/subhrodip/placementportal/audit/privacy/PrivacyHttpRestartIntegrationTest.java": (
        "missing-reason",
        "crossInstitution",
    ),
    "services/document-service/src/test/java/com/subhrodip/placementportal/document/DocumentServiceTest.java": (
        "crossTenantAccessIsDeniedAndMissingDocumentIsHidden",
        "expiredCapabilityIsDeniedBeforeDownloadAudit",
    ),
}


def _load_evidence(root: Path, relative: str) -> tuple[Path, str]:
    path = root / relative
    if not path.is_file():
        raise SystemExit(f"security matrix evidence is missing: {relative}")
    return path, path.read_text(encoding="utf-8")


def _require(text: str, needle: str, relative: str) -> None:
    if needle not in text:
        raise SystemExit(f"security matrix evidence is missing {needle!r} in {relative}")


def run(repo_root: Path) -> None:
    """Validate security matrix fixtures and test evidence."""
    tenant = load_json_strict(repo_root / "contracts/fixtures/tenant-isolation.json")
    mfa = load_json_strict(repo_root / "contracts/fixtures/mfa.json")
    privacy = load_json_strict(repo_root / "contracts/fixtures/privacy-acceptance.json")
    telemetry = load_json_strict(repo_root / "contracts/fixtures/telemetry-smoke.json")

    if tenant.get("expected") != {
        "decision": "DENY",
        "problemStatus": 403,
        "protectedRecordDisclosure": False,
    }:
        raise SystemExit("tenant-isolation fixture is not fail-closed")
    if (
        mfa.get("expected", {}).get("withoutMfa") != "DENY"
        or mfa.get("expected", {}).get("globalMutation") != "ALLOW_WITH_MFA_AND_REASON"
    ):
        raise SystemExit("MFA fixture is not fail-closed")
    if not REQUIRED_PRIVACY_SCENARIOS.issubset(set(privacy.get("scenarios", []))):
        raise SystemExit(
            "privacy fixture is missing a required denial/idempotency/redaction scenario"
        )
    if telemetry.get("expected") != {"sameCorrelation": True, "piiFree": True, "queryText": False}:
        raise SystemExit("telemetry fixture is not privacy-safe")

    for relative, needles in EVIDENCE.items():
        path = repo_root / relative
        resolved_rel = relative
        if not path.is_file() and "/src/test/java/" in relative:
            resolved_rel = (
                relative.replace("/src/test/java/", "/src/test/kotlin/").removesuffix(".java")
                + ".kt"
            )
            path = repo_root / resolved_rel
        _, text = _load_evidence(repo_root, resolved_rel)
        for needle in needles:
            _require(text, needle, resolved_rel)

    print(
        "security matrix contract passed: tenant isolation, MFA/reason, inactive authority, "
        "expiry, audit immutability, and redaction evidence are registered"
    )


def main(argv: list[str] | None = None) -> int:
    _ = argv
    run(default_repo_root())
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
