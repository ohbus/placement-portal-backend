"""Port of scripts/check-security-config.rb with strict YAML SafeLoader validation."""

from __future__ import annotations

import re
from pathlib import Path
from typing import Any

from portal_tools.checks._common import (
    default_repo_root,
    dig,
    load_json_strict,
    load_yaml_strict,
)

JWT_ENV = (
    "${MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_ISSUER}",
    "${MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_AUDIENCE}",
    "${MICRONAUT_SECURITY_TOKEN_JWT_SIGNATURES_JWKS_KEYCLOAK_URL}",
)
REQUIRED_BASE_ENV = "${OTEL_EXPORTER_OTLP_ENDPOINT}"
REQUIRED_MFA_SOURCE = "${MFA_ASSURANCE_SOURCE}"


def _read_text(root: Path, relative: str) -> str:
    path = root / relative
    if not path.is_file():
        raise SystemExit(f"missing required file: {relative}")
    return path.read_text(encoding="utf-8")


def _read_yaml_text(root: Path, relative: str) -> str:
    path = root / relative
    load_yaml_strict(path)
    return path.read_text(encoding="utf-8")


def _require_text(content: str, text: str, label: str) -> None:
    if text not in content:
        raise SystemExit(f"missing {text!r} in {label}")


def _forbid_text(content: str, text: str, label: str) -> None:
    if text in content:
        raise SystemExit(f"forbidden {text!r} in {label}")


def _require_value(actual: Any, expected: Any, description: str) -> None:
    if actual != expected:
        raise SystemExit(f"{description}: expected {expected!r}, got {actual!r}")


def _find_mapper(mappers: list[dict[str, Any]], claim_name: str, label: str) -> dict[str, Any]:
    for mapper in mappers:
        if dig(mapper, "config", "claim.name") == claim_name:
            return mapper
    raise SystemExit(f"{label} is missing")


def run(repo_root: Path) -> None:
    """Validate security, OTLP, Compose, and Keycloak configuration."""
    gateway = _read_yaml_text(repo_root, "services/gateway-service/src/main/resources/application.yml")
    platform = _read_yaml_text(
        repo_root, "services/platform-access-service/src/main/resources/application.yml"
    )
    admin = _read_yaml_text(repo_root, "services/admin-service/src/main/resources/application.yml")
    gateway_local = _read_yaml_text(
        repo_root, "services/gateway-service/src/main/resources/application-local.yml"
    )
    platform_local = _read_yaml_text(
        repo_root, "services/platform-access-service/src/main/resources/application-local.yml"
    )
    admin_local = _read_yaml_text(
        repo_root, "services/admin-service/src/main/resources/application-local.yml"
    )
    observability = _read_yaml_text(repo_root, "infra/observability/application-defaults.yml")
    compose = _read_yaml_text(repo_root, "infra/compose/docker-compose.yml")
    realm = load_json_strict(repo_root / "infra/keycloak/realm-export.json")

    identity_spec = _read_text(
        repo_root,
        "openspec/changes/bootstrap-india-hei-erp-mvp/specs/platform/identity-and-authorization/spec.md",
    )
    delivery_spec = _read_text(
        repo_root,
        "openspec/changes/bootstrap-india-hei-erp-mvp/specs/platform/local-development-and-delivery/spec.md",
    )
    observability_spec = _read_text(
        repo_root,
        "openspec/changes/bootstrap-india-hei-erp-mvp/specs/platform/observability-and-slos/spec.md",
    )
    gateway_readme = _read_text(repo_root, "services/gateway-service/README.md")
    platform_readme = _read_text(repo_root, "services/platform-access-service/README.md")
    operations = _read_text(repo_root, "docs/operations.md")

    for label, content in {
        "gateway application.yml": gateway,
        "platform application.yml": platform,
    }.items():
        for value in JWT_ENV:
            _require_text(content, value, label)
        _require_text(content, "not-before: true", label)
        _require_text(content, REQUIRED_BASE_ENV, label)
        _require_text(content, f"mfa-assurance-source: {REQUIRED_MFA_SOURCE}", label)
        _forbid_text(content, "OTEL_EXPORTER_OTLP_ENDPOINT:http://localhost:4317", label)
        _forbid_text(content, "http://localhost:4317", label)
        _forbid_text(content, "synthetic-test-only", label)
        _forbid_text(content, "MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_ISSUER:", label)
        _forbid_text(content, "MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_AUDIENCE:", label)
        _forbid_text(content, "MICRONAUT_SECURITY_TOKEN_JWT_SIGNATURES_JWKS_KEYCLOAK_URL:", label)

    for label, content in {
        "admin application.yml": admin,
        "observability defaults": observability,
    }.items():
        _require_text(content, REQUIRED_BASE_ENV, label)
        _forbid_text(content, "OTEL_EXPORTER_OTLP_ENDPOINT:http://localhost:4317", label)
        _forbid_text(content, "http://localhost:4317", label)

    for label, content in {
        "gateway application-local.yml": gateway_local,
        "platform application-local.yml": platform_local,
        "admin application-local.yml": admin_local,
    }.items():
        _require_text(
            content,
            "otlp-endpoint: ${OTEL_EXPORTER_OTLP_ENDPOINT:http://localhost:4317}",
            label,
        )

    _require_text(
        gateway_local, "mfa-assurance-source: synthetic-test-only", "gateway application-local.yml"
    )
    _require_text(
        platform_local,
        "mfa-assurance-source: synthetic-test-only",
        "platform application-local.yml",
    )

    for value in (
        "http://localhost:8180/realms/placement-portal-local",
        "placement-portal-api",
        "http://localhost:8180/realms/placement-portal-local/protocol/openid-connect/certs",
    ):
        _require_text(gateway_local, value, "gateway application-local.yml")
        _require_text(platform_local, value, "platform application-local.yml")

    _require_text(compose, "MICRONAUT_ENVIRONMENTS: local", "infra/compose/docker-compose.yml")
    _require_text(
        compose, "MFA_ASSURANCE_SOURCE: synthetic-test-only", "infra/compose/docker-compose.yml"
    )
    _require_text(
        compose, "OTEL_EXPORTER_OTLP_ENDPOINT: http://alloy:4317", "infra/compose/docker-compose.yml"
    )
    _require_text(
        compose,
        "MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_AUDIENCE: placement-portal-api",
        "infra/compose/docker-compose.yml",
    )

    for service_name in ("academics-attendance-service", "assessment-result-service"):
        match = re.search(
            rf"^  {re.escape(service_name)}:.*?(?=^  [a-z0-9-]+:\s*$|\Z)",
            compose,
            re.MULTILINE | re.DOTALL,
        )
        if not match:
            raise SystemExit(f"{service_name} Compose definition is missing")
        service_block = match.group(0)
        for setting in (
            "MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_ISSUER:",
            "MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_AUDIENCE:",
            "MICRONAUT_SECURITY_TOKEN_JWT_SIGNATURES_JWKS_KEYCLOAK_URL:",
        ):
            _require_text(service_block, setting, f"{service_name} Compose JWT configuration")

    _require_value(
        dig(realm, "attributes", "mfa_assurance_mode"),
        "synthetic-test-only",
        "local Keycloak realm MFA mode",
    )

    users = realm.get("users", [])
    provider_admin = next((u for u in users if u.get("username") == "provider-admin"), None)
    if not provider_admin:
        raise SystemExit("local Keycloak provider-admin fixture is missing")
    _require_value(
        provider_admin.get("id"),
        "00000000-0000-0000-0000-0000000000f1",
        "local Keycloak provider-admin immutable subject",
    )
    _require_value(
        dig(provider_admin, "attributes", "mfa_assurance"),
        ["MFA_RECENT"],
        "local Keycloak provider-admin MFA claim",
    )
    _require_value(
        dig(provider_admin, "attributes", "mfa_assurance_source"),
        ["synthetic-test-only"],
        "local Keycloak provider-admin MFA source",
    )

    privacy_subject = next((u for u in users if u.get("username") == "privacy-subject"), None)
    if not privacy_subject:
        raise SystemExit("local Keycloak privacy-subject fixture is missing")
    _require_value(
        privacy_subject.get("id"),
        "00000000-0000-0000-0000-0000000000f2",
        "local Keycloak privacy-subject immutable subject",
    )
    _require_value(
        dig(privacy_subject, "attributes", "institution_id"),
        ["00000000-0000-0000-0000-000000000001"],
        "local Keycloak privacy-subject institution scope",
    )
    _require_value(
        dig(privacy_subject, "attributes", "privacy_subject_verified"),
        ["true"],
        "local Keycloak privacy-subject verification claim",
    )
    _require_value(
        dig(privacy_subject, "attributes", "privacy_challenge_id"),
        ["00000000-0000-0000-0000-0000000000c1"],
        "local Keycloak privacy-subject fixed challenge",
    )
    _require_value(
        dig(privacy_subject, "attributes", "privacy_verification_expires_at"),
        ["2099-01-01T00:00:00Z"],
        "local Keycloak privacy-subject verification expiry",
    )
    _require_value(
        dig(privacy_subject, "credentials", 0, "value"),
        "example-only-change-me",
        "local Keycloak privacy-subject synthetic password",
    )

    mappers = [
        mapper
        for client in realm.get("clients", [])
        for mapper in client.get("protocolMappers", [])
    ]
    mfa_mapper = _find_mapper(mappers, "mfa_assurance", "local Keycloak MFA mapper")
    source_mapper = _find_mapper(mappers, "mfa_assurance_source", "local Keycloak MFA source mapper")
    roles_mapper = _find_mapper(mappers, "roles", "local Keycloak realm roles mapper")
    privacy_verified_mapper = _find_mapper(
        mappers, "privacy_subject_verified", "local Keycloak privacy verification mapper"
    )
    privacy_challenge_mapper = _find_mapper(
        mappers, "privacy_challenge_id", "local Keycloak privacy challenge mapper"
    )
    privacy_expiry_mapper = _find_mapper(
        mappers, "privacy_verification_expires_at", "local Keycloak privacy expiry mapper"
    )

    _require_value(
        dig(mfa_mapper, "config", "user.attribute"),
        "mfa_assurance",
        "local Keycloak MFA mapper source attribute",
    )
    _require_value(
        dig(mfa_mapper, "config", "access.token.claim"),
        "true",
        "local Keycloak MFA mapper access-token claim",
    )
    _require_value(
        dig(source_mapper, "config", "user.attribute"),
        "mfa_assurance_source",
        "local Keycloak MFA source mapper source attribute",
    )
    _require_value(
        dig(source_mapper, "config", "access.token.claim"),
        "true",
        "local Keycloak MFA source mapper access-token claim",
    )
    _require_value(
        roles_mapper.get("protocolMapper"),
        "oidc-usermodel-realm-role-mapper",
        "local Keycloak realm roles mapper type",
    )
    _require_value(
        dig(roles_mapper, "config", "multivalued"),
        "true",
        "local Keycloak realm roles mapper multivalued claim",
    )
    _require_value(
        dig(roles_mapper, "config", "access.token.claim"),
        "true",
        "local Keycloak realm roles mapper access-token claim",
    )

    for mapper, attr_name in (
        (privacy_verified_mapper, "privacy_subject_verified"),
        (privacy_challenge_mapper, "privacy_challenge_id"),
        (privacy_expiry_mapper, "privacy_verification_expires_at"),
    ):
        _require_value(
            dig(mapper, "config", "user.attribute"),
            attr_name,
            f"local Keycloak {attr_name} mapper source attribute",
        )
        _require_value(
            dig(mapper, "config", "access.token.claim"),
            "true",
            f"local Keycloak {attr_name} mapper access-token claim",
        )

    _require_text(
        identity_spec,
        "MFA_ASSURANCE_SOURCE=authenticator-backed",
        "identity-and-authorization spec",
    )
    _require_text(identity_spec, "synthetic-test-only", "identity-and-authorization spec")
    _require_text(
        delivery_spec, "OTEL_EXPORTER_OTLP_ENDPOINT", "local-development-and-delivery spec"
    )
    _require_text(delivery_spec, "authenticator-backed", "local-development-and-delivery spec")
    _require_text(observability_spec, "OTEL_EXPORTER_OTLP_ENDPOINT", "observability-and-slos spec")
    _require_text(gateway_readme, "MFA_ASSURANCE_SOURCE=authenticator-backed", "gateway README")
    _require_text(platform_readme, "MFA_ASSURANCE_SOURCE=authenticator-backed", "platform README")
    _require_text(operations, "MFA_ASSURANCE_SOURCE=authenticator-backed", "operations guide")

    print("security configuration passed")


def main(argv: list[str] | None = None) -> int:
    _ = argv
    run(default_repo_root())
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
