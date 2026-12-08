#!/usr/bin/env bash
# Internal implementation of `make security-matrix`; invoke the Make target for repository workflow.
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"

python3 - "$repo_root" <<'PY'
import json
import sys
from pathlib import Path

root = Path(sys.argv[1])

def load(relative):
    path = root / relative
    if not path.is_file():
        raise SystemExit(f"security matrix evidence is missing: {relative}")
    return path, path.read_text()

def require(text, needle, relative):
    if needle not in text:
        raise SystemExit(f"security matrix evidence is missing {needle!r} in {relative}")

tenant_path = root / "contracts/fixtures/tenant-isolation.json"
mfa_path = root / "contracts/fixtures/mfa.json"
privacy_path = root / "contracts/fixtures/privacy-acceptance.json"
telemetry_path = root / "contracts/fixtures/telemetry-smoke.json"
tenant = json.loads(tenant_path.read_text())
mfa = json.loads(mfa_path.read_text())
privacy = json.loads(privacy_path.read_text())
telemetry = json.loads(telemetry_path.read_text())

if tenant["expected"] != {"decision": "DENY", "problemStatus": 403, "protectedRecordDisclosure": False}:
    raise SystemExit("tenant-isolation fixture is not fail-closed")
if mfa["expected"].get("withoutMfa") != "DENY" or mfa["expected"].get("globalMutation") != "ALLOW_WITH_MFA_AND_REASON":
    raise SystemExit("MFA fixture is not fail-closed")
required_privacy = {
    "unverified-request-denied-without-disclosure",
    "cross-institution-request-denied-without-disclosure",
    "duplicate-request-and-operation-is-idempotent",
    "telemetry-excludes-prohibited-pii",
}
if not required_privacy.issubset(set(privacy["scenarios"])):
    raise SystemExit("privacy fixture is missing a required denial/idempotency/redaction scenario")
if telemetry["expected"] != {"sameCorrelation": True, "piiFree": True, "queryText": False}:
    raise SystemExit("telemetry fixture is not privacy-safe")

evidence = {
    "scripts/stack-e2e.sh": (
        "REASON_REQUIRED",
        "assert_domain_authentication_boundaries",
        "MFA_RECENT",
    ),
    "scripts/check-contracts.py": ("FORBIDDEN", "institution", "MFA"),
    "scripts/verify-telemetry.sh": ("query_text", "forbidden", "piiFree"),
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
for relative, needles in evidence.items():
    path = root / relative
    if not path.is_file() and "/src/test/java/" in relative:
        kotlin_relative = relative.replace("/src/test/java/", "/src/test/kotlin/").removesuffix(".java") + ".kt"
        path = root / kotlin_relative
        relative = kotlin_relative
    _, text = load(str(path.relative_to(root)))
    for needle in needles:
        require(text, needle, relative)

print("security matrix contract passed: tenant isolation, MFA/reason, inactive authority, expiry, audit immutability, and redaction evidence are registered")
PY
