"""Parity and negative tests for ported Ruby and Shell repository checks."""

from __future__ import annotations

import shutil
import subprocess
import sys
from pathlib import Path

import pytest

from portal_tools.checks import (
    architecture,
    ci_delivery_matrix,
    domain_docs,
    error_catalog,
    ownership,
    package_references,
    privacy,
    security_config,
    security_matrix,
    verify_contracts,
)
from portal_tools.checks import (
    format as format_check,
)
from portal_tools.checks._common import default_repo_root, load_yaml_strict

REPO_ROOT = default_repo_root()


def _copy_files(src_root: Path, dst_root: Path, relatives: list[str]) -> None:
    for relative in relatives:
        src = src_root / relative
        dst = dst_root / relative
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, dst)


@pytest.mark.parametrize(
    ("module_name", "extra_args"),
    [
        ("error_catalog", [str(REPO_ROOT / "contracts")]),
        ("ownership", [str(REPO_ROOT / "contracts")]),
        ("package_references", []),
        ("security_config", []),
        ("security_matrix", []),
        ("privacy", []),
        ("architecture", []),
        ("format", []),
        ("domain_docs", []),
        ("verify_contracts", []),
        ("ci_delivery_matrix", []),
    ],
)
def test_ported_checks_pass_against_repo(module_name: str, extra_args: list[str]) -> None:
    """Verify all 11 ported checks pass when invoked via python -m against the repo."""
    result = subprocess.run(
        [sys.executable, "-m", f"portal_tools.checks.{module_name}", *extra_args],
        cwd=REPO_ROOT,
        capture_output=True,
        text=True,
        check=False,
    )
    assert result.returncode == 0, (
        f"{module_name} failed (rc={result.returncode}):\n"
        f"stdout:\n{result.stdout}\nstderr:\n{result.stderr}"
    )


def test_strict_yaml_rejects_aliases(tmp_path: Path) -> None:
    """Verify StrictSafeLoader fails closed on YAML aliases."""
    yaml_file = tmp_path / "aliases.yaml"
    yaml_file.write_text("base: &anchor\n  a: 1\ncopy: *anchor\n", encoding="utf-8")
    with pytest.raises(SystemExit, match="YAML aliases are not allowed"):
        load_yaml_strict(yaml_file)


def test_security_config_rejects_invalid_yaml_and_duplicate_keys(tmp_path: Path) -> None:
    """Verify security_config fails closed on invalid YAML and duplicate keys."""
    required = [
        "services/gateway-service/src/main/resources/application.yml",
        "services/platform-access-service/src/main/resources/application.yml",
        "services/admin-service/src/main/resources/application.yml",
        "services/gateway-service/src/main/resources/application-local.yml",
        "services/platform-access-service/src/main/resources/application-local.yml",
        "services/admin-service/src/main/resources/application-local.yml",
        "infra/observability/application-defaults.yml",
        "infra/compose/docker-compose.yml",
        "infra/keycloak/realm-export.json",
        "openspec/changes/bootstrap-india-hei-erp-mvp/specs/platform/identity-and-authorization/spec.md",
        "openspec/changes/bootstrap-india-hei-erp-mvp/specs/platform/local-development-and-delivery/spec.md",
        "openspec/changes/bootstrap-india-hei-erp-mvp/specs/platform/observability-and-slos/spec.md",
        "services/gateway-service/README.md",
        "services/platform-access-service/README.md",
        "docs/operations.md",
    ]
    _copy_files(REPO_ROOT, tmp_path, required)

    # Duplicate key case
    gateway_yml = tmp_path / "services/gateway-service/src/main/resources/application.yml"
    original = gateway_yml.read_text(encoding="utf-8")
    gateway_yml.write_text(original + "\nmicronaut:\n  duplicate: 1\n", encoding="utf-8")
    with pytest.raises(SystemExit, match="duplicate key"):
        security_config.run(tmp_path)

    # Invalid YAML syntax case
    gateway_yml.write_text("micronaut: [unclosed\n", encoding="utf-8")
    with pytest.raises(SystemExit, match="invalid YAML"):
        security_config.run(tmp_path)


def test_security_matrix_fails_on_missing_evidence(tmp_path: Path) -> None:
    """Verify security_matrix fails when required evidence file or marker is missing."""
    _copy_files(
        REPO_ROOT,
        tmp_path,
        [
            "contracts/fixtures/tenant-isolation.json",
            "contracts/fixtures/mfa.json",
            "contracts/fixtures/privacy-acceptance.json",
            "contracts/fixtures/telemetry-smoke.json",
        ],
    )
    with pytest.raises(SystemExit, match="security matrix evidence is missing"):
        security_matrix.run(tmp_path)


def test_privacy_fails_on_missing_evidence(tmp_path: Path) -> None:
    """Verify privacy fails when privacy contracts or fixtures are missing."""
    shutil.copytree(REPO_ROOT / "contracts/privacy", tmp_path / "contracts/privacy")
    with pytest.raises(SystemExit, match="missing JSON file"):
        privacy.run(tmp_path)


def test_package_references_rejects_fqn(tmp_path: Path) -> None:
    """Verify package_references rejects inline fully-qualified names."""
    kt_file = tmp_path / "services/sample/src/main/kotlin/Example.kt"
    kt_file.parent.mkdir(parents=True, exist_ok=True)
    kt_file.write_text(
        "package com.subhrodip.placementportal.sample\n\n"
        "class Example {\n"
        "    val now = java.time.Instant.now()\n"
        "}\n",
        encoding="utf-8",
    )
    assert package_references.run(tmp_path) == 1


def test_format_rejects_trailing_whitespace(tmp_path: Path) -> None:
    """Verify format check fails when a text file has trailing whitespace."""
    sample = tmp_path / "sample.txt"
    sample.write_text("clean line\ntrailing space   \n", encoding="utf-8")
    assert format_check.run(tmp_path) == 1


def test_architecture_rejects_violations(tmp_path: Path) -> None:
    """Verify architecture check rejects persistence/SQL and cross-service dependencies."""
    kt_file = tmp_path / "services/sample/src/main/kotlin/BadEntity.kt"
    kt_file.parent.mkdir(parents=True, exist_ok=True)
    kt_file.write_text(
        "import jakarta.persistence.Entity\n@Entity\nclass BadEntity\n",
        encoding="utf-8",
    )
    assert architecture.run(tmp_path) == 1

    kt_file.unlink()
    gradle_file = tmp_path / "services/sample/build.gradle.kts"
    gradle_file.write_text('dependencies {\n    implementation(project(":services:other"))\n}\n', encoding="utf-8")
    assert architecture.run(tmp_path) == 1


def test_ci_delivery_matrix_fails_on_missing_artifact(tmp_path: Path) -> None:
    """Verify ci_delivery_matrix fails when an expected service is missing from the native matrix."""
    _copy_files(
        REPO_ROOT,
        tmp_path,
        [
            ".github/workflows/_reusable-ci.yml",
            ".github/workflows/ci.yml",
            ".github/workflows/ci-pr.yml",
            ".github/workflows/ci-branch.yml",
            "infra/compose/docker-compose.yml",
            "infra/docker/native-service.Dockerfile",
        ],
    )
    reusable = tmp_path / ".github/workflows/_reusable-ci.yml"
    text = reusable.read_text(encoding="utf-8")
    reusable.write_text(text.replace("          - admin-service\n", ""), encoding="utf-8")
    with pytest.raises(SystemExit, match="admin-service"):
        ci_delivery_matrix.run(tmp_path)


def test_ci_delivery_matrix_rejects_missing_native_verification_steps(tmp_path: Path) -> None:
    """Verify ci_delivery_matrix rejects missing native container or artifact verification."""
    _copy_files(
        REPO_ROOT,
        tmp_path,
        [
            ".github/workflows/_reusable-ci.yml",
            ".github/workflows/ci.yml",
            ".github/workflows/ci-pr.yml",
            ".github/workflows/ci-branch.yml",
            "infra/compose/docker-compose.yml",
            "infra/docker/native-service.Dockerfile",
        ],
    )
    reusable = tmp_path / ".github/workflows/_reusable-ci.yml"
    original = reusable.read_text(encoding="utf-8")

    reusable.write_text(
        original.replace("portal_tools.delivery.native_container", "removed_container_check"),
        encoding="utf-8",
    )
    with pytest.raises(SystemExit, match="missing bounded container startup verification"):
        ci_delivery_matrix.run(tmp_path)

    reusable.write_text(
        original.replace("portal_tools.delivery.native_artifact", "removed_artifact_check"),
        encoding="utf-8",
    )
    with pytest.raises(SystemExit, match="missing architecture-specific executable verification"):
        ci_delivery_matrix.run(tmp_path)


def test_ci_delivery_matrix_rejects_jvm_oci_build_set_drift(tmp_path: Path) -> None:
    """Verify JVM OCI packaging builds every Compose buildable service in ci-oci."""
    _copy_files(
        REPO_ROOT,
        tmp_path,
        [
            ".github/workflows/_reusable-ci.yml",
            ".github/workflows/ci.yml",
            ".github/workflows/ci-pr.yml",
            ".github/workflows/ci-branch.yml",
            "infra/compose/docker-compose.yml",
            "infra/docker/native-service.Dockerfile",
        ],
    )
    reusable = tmp_path / ".github/workflows/_reusable-ci.yml"
    original = reusable.read_text(encoding="utf-8")

    reusable.write_text(
        original.replace(
            "INFRA_SERVICES=(postgres admin-db-init kafka-init minio-init)",
            "INFRA_SERVICES=(postgres kafka-init minio-init)",
        ).replace("            admin-db-init admin-migration\n", "            admin-migration\n"),
        encoding="utf-8",
    )
    with pytest.raises(SystemExit, match="admin-db-init"):
        ci_delivery_matrix.run(tmp_path)

    reusable.write_text(
        original.replace("            admin-service\n          )", "            admin-service-extra\n          )", 1),
        encoding="utf-8",
    )
    with pytest.raises(SystemExit, match="admin-service"):
        ci_delivery_matrix.run(tmp_path)

    reusable.write_text(
        original.replace(
            "      - name: Verify Docker package artifacts\n        env:\n          COMPOSE_PROJECT_NAME: ci-oci",
            "      - name: Verify Docker package artifacts\n        env:\n          COMPOSE_PROJECT_NAME: wrong-project",
        ).replace(
            "      - name: Build all JVM installDist\n        run:",
            "      - name: Build all JVM installDist\n        env:\n          COMPOSE_PROJECT_NAME: ci-oci\n        run:",
        ),
        encoding="utf-8",
    )
    with pytest.raises(SystemExit, match="COMPOSE_PROJECT_NAME=ci-oci"):
        ci_delivery_matrix.run(tmp_path)

    reusable.write_text(
        original.replace(
            "      - name: Build JVM install distributions\n        run: ./gradlew installDist --no-daemon\n",
            "",
        ),
        encoding="utf-8",
    )
    with pytest.raises(SystemExit, match="full-verification job must build JVM install distributions"):
        ci_delivery_matrix.run(tmp_path)


def test_ci_delivery_matrix_rejects_missing_pr_reusable_package_permission(tmp_path: Path) -> None:
    """Verify PR callers grant the reusable native OCI job its package scope."""
    _copy_files(
        REPO_ROOT,
        tmp_path,
        [
            ".github/workflows/_reusable-ci.yml",
            ".github/workflows/ci.yml",
            ".github/workflows/ci-pr.yml",
            ".github/workflows/ci-branch.yml",
            "infra/compose/docker-compose.yml",
            "infra/docker/native-service.Dockerfile",
        ],
    )
    ci_pr = tmp_path / ".github/workflows/ci-pr.yml"
    original = ci_pr.read_text(encoding="utf-8")
    ci_pr.write_text(original.replace("      packages: write\n", "", 1), encoding="utf-8")
    with pytest.raises(SystemExit, match="packages: write"):
        ci_delivery_matrix.run(tmp_path)


def test_error_catalog_rejects_mismatch_duplicate_and_missing_runbook(tmp_path: Path) -> None:
    """Verify error_catalog fails closed on runtime mismatch, duplicates, and missing runbooks."""
    _copy_files(
        REPO_ROOT,
        tmp_path,
        [
            "contracts/errors/error-catalog.yaml",
            "libs/errors/src/main/kotlin/com/subhrodip/placementportal/errors/ErrorCatalog.kt",
            "docs/error-handling.md",
        ],
    )
    shutil.copytree(
        REPO_ROOT / "docs/operations/runbooks/errors",
        tmp_path / "docs/operations/runbooks/errors",
    )
    contracts_dir = tmp_path / "contracts"

    # Missing runbook
    error_handling = tmp_path / "docs/error-handling.md"
    error_handling.unlink()
    with pytest.raises(SystemExit, match="runbook does not exist"):
        error_catalog.run(contracts_dir)
    shutil.copy2(REPO_ROOT / "docs/error-handling.md", error_handling)

    # Runtime mismatch
    catalog_path = contracts_dir / "errors/error-catalog.yaml"
    catalog_orig = catalog_path.read_text(encoding="utf-8")
    catalog_path.write_text(
        catalog_orig.replace("httpStatus: 401", "httpStatus: 403", 1),
        encoding="utf-8",
    )
    with pytest.raises(SystemExit, match="runtime catalog mismatch"):
        error_catalog.run(contracts_dir)
    catalog_path.write_text(catalog_orig, encoding="utf-8")

    # Duplicate errorName in runtime catalog
    kt_path = tmp_path / "libs/errors/src/main/kotlin/com/subhrodip/placementportal/errors/ErrorCatalog.kt"
    kt_text = kt_path.read_text(encoding="utf-8")
    marker = "@JvmField val AUTHENTICATION_REQUIRED ="
    assert marker in kt_text
    kt_path.write_text(
        kt_text.replace(marker, '@JvmField val DUP_AUTH = define("AUTHENTICATION_ERROR", 900101, "AUTHENTICATION_REQUIRED", "t", "d", "k", 401, ErrorSeverity.INFO, RetryPolicy.REAUTHENTICATE, DisclosurePolicy.PUBLIC, ErrorLayer.SECURITY, ErrorCategory.MISSING)\n    ' + marker, 1),
        encoding="utf-8",
    )
    with pytest.raises(SystemExit, match="duplicate errorName in runtime catalog"):
        error_catalog.run(contracts_dir)


def test_ownership_rejects_unknown_owner_and_unversioned_path(tmp_path: Path) -> None:
    """Verify ownership fails closed on unknown owners and unversioned command paths."""
    _copy_files(
        REPO_ROOT,
        tmp_path,
        [
            "contracts/ownership/service-map.yaml",
            "contracts/ownership/commands.yaml",
            "contracts/ownership/events.yaml",
        ],
    )
    contracts_dir = tmp_path / "contracts"
    commands_path = contracts_dir / "ownership/commands.yaml"
    orig = commands_path.read_text(encoding="utf-8")

    commands_path.write_text(orig.replace("owner: ", "owner: unknown-", 1), encoding="utf-8")
    with pytest.raises(SystemExit, match="unknown owner"):
        ownership.run(contracts_dir)

    commands_path.write_text(orig.replace("/api/v1/", "/api/v0/", 1), encoding="utf-8")
    with pytest.raises(SystemExit, match="unversioned command path"):
        ownership.run(contracts_dir)


def test_domain_docs_rejects_missing_doc_and_pattern(tmp_path: Path) -> None:
    """Verify domain_docs fails closed when required docs or patterns are missing."""
    _copy_files(REPO_ROOT, tmp_path, list(domain_docs.REQUIRED_FILES))

    comm_readme = tmp_path / "services/communication-service/README.md"
    comm_readme.write_text("# Communication Service\n", encoding="utf-8")
    with pytest.raises(SystemExit, match="missing documentation reference"):
        domain_docs.run(tmp_path)

    comm_readme.unlink()
    with pytest.raises(SystemExit, match="missing documentation contract"):
        domain_docs.run(tmp_path)


def test_direct_in_process_helpers() -> None:
    """Verify domain_docs, ownership, error_catalog, and verify_contracts run cleanly in-process."""
    domain_docs.run(REPO_ROOT)
    ownership.run(REPO_ROOT / "contracts")
    error_catalog.run(REPO_ROOT / "contracts")
    verify_contracts.run(REPO_ROOT)
