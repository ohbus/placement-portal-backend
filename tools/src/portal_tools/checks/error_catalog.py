"""Port of scripts/check-error-catalog.rb."""

from __future__ import annotations

import re
import sys
from pathlib import Path
from typing import Any

from portal_tools.checks._common import default_repo_root, load_yaml_strict

EXPECTED_IDENTITY = {
    "numericCode": "six-digit immutable integer",
    "errorName": "SCREAMING_SNAKE_CASE immutable name",
    "requestId": "canonical request UUID",
    "correlationId": "v1 compatibility alias equal to requestId",
}

EXPECTED_PUBLIC_RESPONSE_RULES = {
    "allowed": [
        "type",
        "title",
        "status",
        "detail",
        "instance",
        "code",
        "numericCode",
        "errorName",
        "source",
        "requestId",
        "timestamp",
        "correlationId",
        "messageKey",
        "violations",
    ],
    "forbidden": [
        "stackTrace",
        "exceptionClass",
        "cause",
        "sql",
        "token",
        "secret",
        "credential",
        "rawPayload",
        "unrestrictedExceptionMessage",
    ],
}

EXPECTED_TRANSPORT_DEFAULTS = ["REST", "MESSAGING"]

ALLOWED_CATEGORIES = {
    "VALIDATION",
    "MISSING",
    "CONFLICT",
    "STATE",
    "BUSINESS_RULE",
    "DATA_CONSISTENCY",
    "COMMUNICATION",
    "AVAILABILITY",
    "INTERNAL",
}
ALLOWED_LAYERS = {
    "INTERFACE",
    "APPLICATION",
    "DOMAIN",
    "PERSISTENCE",
    "MESSAGING",
    "INTEGRATION",
    "SECURITY",
    "INFRASTRUCTURE",
    "SHARED_RUNTIME",
}
ALLOWED_RETRY_POLICIES = {"NEVER", "RETRY_AFTER", "REAUTHENTICATE", "IDEMPOTENT_RETRY", "RESYNC"}
ALLOWED_DISCLOSURE_POLICIES = {
    "PUBLIC",
    "RESOURCE_HIDDEN_WHEN_UNAUTHORIZED",
    "INTERNAL_REDACTED",
}
ALLOWED_TRANSPORTS = {"REST", "MESSAGING", "STARTUP", "SCHEDULED", "DEPENDENCY"}

SCREAMING_SNAKE_RE = re.compile(r"\A[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)*\Z")
SIX_DIGITS_RE = re.compile(r"\A\d{6}\Z")
FIELDS_TO_COMPARE = (
    "code",
    "numericCode",
    "errorName",
    "safeDetail",
    "messageKey",
    "title",
    "httpStatus",
    "source",
    "owner",
    "runbook",
    "severity",
    "retryPolicy",
    "disclosurePolicy",
    "layer",
    "category",
)

KOTLIN_DEFAULTS_RE = re.compile(
    r'private fun define\(.*?= define\(.*?,\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)",\s*severity,',
    re.DOTALL,
)
JAVA_DEFAULTS_RE = re.compile(
    r'return define\(code,\s*numericCode,\s*errorName,\s*title,\s*safeDetail,\s*messageKey,\s*httpStatus,\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)",',
    re.DOTALL,
)
KOTLIN_DEF_RE = re.compile(r"@JvmField\s+val\s+\w+\s*=\s*define\((.*?)\)\n", re.DOTALL)
JAVA_DEF_RE = re.compile(r"public static final ErrorDefinition \w+ = define\((.*?)\);", re.DOTALL)
DEF_BODY_RE = re.compile(
    r'"([^"]+)",\s*(\d+),\s*"([A-Z][A-Z0-9]*(?:_[A-Z0-9]+)*)",\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)",\s*(\d+),\s*'
    r'(?:"([^"]+)",\s*"([^"]+)",\s*"([^"]+)",\s*)?'
    r"ErrorSeverity\.([A-Z]+),\s*RetryPolicy\.([A-Z_]+),\s*DisclosurePolicy\.([A-Z_]+),\s*"
    r"ErrorLayer\.([A-Z_]+),\s*ErrorCategory\.([A-Z_]+)\s*\Z"
)


def _is_int(value: Any) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _require_key(mapping: dict[str, Any], key: str) -> Any:
    if key not in mapping:
        raise SystemExit(f"missing required key {key!r}")
    return mapping[key]


def _parse_runtime_catalog(repository_root: Path) -> list[dict[str, Any]]:
    java_path = (
        repository_root
        / "libs/errors/src/main/java/com/subhrodip/placementportal/errors/ErrorCatalog.java"
    )
    kotlin_path = (
        repository_root
        / "libs/errors/src/main/kotlin/com/subhrodip/placementportal/errors/ErrorCatalog.kt"
    )
    runtime_path = kotlin_path if kotlin_path.is_file() else java_path
    if not runtime_path.is_file():
        raise SystemExit(f"runtime error catalog is missing: {runtime_path}")

    source = runtime_path.read_text(encoding="utf-8")
    is_kotlin = runtime_path.suffix == ".kt"
    default_match = (KOTLIN_DEFAULTS_RE if is_kotlin else JAVA_DEFAULTS_RE).search(source)
    if not default_match:
        raise SystemExit("runtime catalog defaults are missing")
    runtime_defaults = default_match.groups()

    def_pattern = KOTLIN_DEF_RE if is_kotlin else JAVA_DEF_RE
    definitions: list[dict[str, Any]] = []
    for body in def_pattern.findall(source):
        normalized = re.sub(r"\s+", " ", body)
        fields = DEF_BODY_RE.match(normalized)
        if not fields:
            raise SystemExit(f"could not parse runtime error catalog definition: {body}")
        captures = fields.groups()
        source_val, owner_val, runbook_val = captures[7], captures[8], captures[9]
        if source_val is None:
            source_val, owner_val, runbook_val = runtime_defaults
        definitions.append(
            {
                "code": captures[0],
                "numericCode": int(captures[1]),
                "errorName": captures[2],
                "title": captures[3],
                "safeDetail": captures[4],
                "messageKey": captures[5],
                "httpStatus": int(captures[6]),
                "source": source_val,
                "owner": owner_val,
                "runbook": runbook_val,
                "severity": captures[10],
                "retryPolicy": captures[11],
                "disclosurePolicy": captures[12],
                "layer": captures[13],
                "category": captures[14],
            }
        )
    return definitions


def run(contracts_root: Path) -> None:
    """Validate the error catalog contract against runtime definitions."""
    path = contracts_root / "errors" / "error-catalog.yaml"
    catalog = load_yaml_strict(path)
    if not isinstance(catalog, dict):
        raise SystemExit("catalog must be a mapping")
    if catalog.get("version") != "1":
        raise SystemExit("unsupported catalog version")
    if catalog.get("problemMediaType") != "application/problem+json":
        raise SystemExit("unsupported problem media type")
    if catalog.get("identity") != EXPECTED_IDENTITY:
        raise SystemExit("identity metadata is invalid")
    if catalog.get("publicResponseRules") != EXPECTED_PUBLIC_RESPONSE_RULES:
        raise SystemExit("publicResponseRules metadata is invalid")
    if catalog.get("transportDefaults") != EXPECTED_TRANSPORT_DEFAULTS:
        raise SystemExit("transportDefaults metadata is invalid")

    errors = catalog.get("errors")
    if not isinstance(errors, list) or not errors:
        raise SystemExit("error catalog must contain errors")

    repository_root = contracts_root.resolve().parent
    runtime_definitions = _parse_runtime_catalog(repository_root)

    runtime_by_name = {entry["errorName"]: entry for entry in runtime_definitions}
    if len(runtime_by_name) != len(runtime_definitions):
        raise SystemExit("duplicate errorName in runtime catalog")
    catalog_by_name = {_require_key(entry, "errorName"): entry for entry in errors}
    if sorted(runtime_by_name) != sorted(catalog_by_name):
        raise SystemExit("runtime error catalog does not match contract catalog")

    for error_name, runtime_entry in runtime_by_name.items():
        contract_entry = catalog_by_name[error_name]
        for field in FIELDS_TO_COMPARE:
            r_val = runtime_entry[field]
            c_val = _require_key(contract_entry, field)
            if r_val != c_val:
                raise SystemExit(
                    f"runtime catalog mismatch for {error_name}.{field}: "
                    f"runtime={r_val!r} contract={c_val!r}"
                )

    names = [_require_key(entry, "errorName") for entry in errors]
    codes = [_require_key(entry, "numericCode") for entry in errors]
    if len(set(names)) != len(names):
        raise SystemExit("duplicate errorName")
    if len(set(codes)) != len(codes):
        raise SystemExit("duplicate numericCode")

    for entry in errors:
        numeric_code = _require_key(entry, "numericCode")
        if not SIX_DIGITS_RE.match(str(numeric_code)):
            raise SystemExit(f"numericCode must be six digits: {numeric_code}")
        error_name = _require_key(entry, "errorName")
        if not isinstance(error_name, str) or not SCREAMING_SNAKE_RE.match(error_name):
            raise SystemExit("errorName must be SCREAMING_SNAKE_CASE")
        code = _require_key(entry, "code")
        if not isinstance(code, str) or not SCREAMING_SNAKE_RE.match(code):
            raise SystemExit("code must be SCREAMING_SNAKE_CASE")
        safe_detail = str(_require_key(entry, "safeDetail") or "")
        if not (1 <= len(safe_detail) <= 512):
            raise SystemExit("safeDetail is missing or unbounded")
        http_status = _require_key(entry, "httpStatus")
        if not _is_int(http_status) or not (400 <= http_status <= 599):
            raise SystemExit("httpStatus must be 4xx or 5xx")
        category = _require_key(entry, "category")
        if category not in ALLOWED_CATEGORIES:
            raise SystemExit("unsupported category")
        if _require_key(entry, "layer") not in ALLOWED_LAYERS:
            raise SystemExit("unsupported layer")
        retry_policy = _require_key(entry, "retryPolicy")
        if retry_policy not in ALLOWED_RETRY_POLICIES:
            raise SystemExit("unsupported retry policy")
        if _require_key(entry, "disclosurePolicy") not in ALLOWED_DISCLOSURE_POLICIES:
            raise SystemExit("unsupported disclosure policy")
        if not str(_require_key(entry, "source") or ""):
            raise SystemExit("source is missing")
        if not str(_require_key(entry, "owner") or ""):
            raise SystemExit("owner is missing")

        transports = entry.get("transports", EXPECTED_TRANSPORT_DEFAULTS)
        if not isinstance(transports, list) or not transports:
            raise SystemExit("transports are missing")
        if len(set(transports)) != len(transports):
            raise SystemExit("duplicate transport")
        if not all(t in ALLOWED_TRANSPORTS for t in transports):
            raise SystemExit("unsupported transport")

        if retry_policy == "RETRY_AFTER" and http_status not in (429, 503):
            raise SystemExit("RETRY_AFTER requires HTTP 429 or 503")
        if retry_policy == "REAUTHENTICATE" and http_status not in (401, 403):
            raise SystemExit("REAUTHENTICATE requires HTTP 401 or 403")

        runbook = entry.get("runbook")
        if (
            _require_key(entry, "severity") == "CRITICAL"
            or retry_policy != "NEVER"
            or category in ("DATA_CONSISTENCY", "AVAILABILITY")
        ) and not str(runbook or ""):
            raise SystemExit(f"runbook required for operational error {error_name}")
        if runbook and not (repository_root / str(runbook)).is_file():
            raise SystemExit(f"runbook does not exist: {runbook}")

    print(f"error catalog checks passed: {len(errors)} definitions")


def main(argv: list[str] | None = None) -> int:
    args = sys.argv[1:] if argv is None else argv
    if args:
        contracts_root = Path(args[0])
    else:
        cwd_contracts = Path("contracts")
        contracts_root = cwd_contracts if cwd_contracts.is_dir() else default_repo_root() / "contracts"
    run(contracts_root)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
