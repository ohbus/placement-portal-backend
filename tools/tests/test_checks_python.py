"""Tests for ported Python repository validation checks."""

from __future__ import annotations

import json
import subprocess
import sys
from pathlib import Path

import pytest

from portal_tools.checks import (
    academics_fixture,
    contract_compatibility,
    contracts,
    kotlin_migration_boundary,
    kotlin_runtime_contracts,
    recovery_evidence,
    run_recovery_evidence,
    synthetic_journey,
)
from portal_tools.checks._common import load_yaml_strict

REPO_ROOT = Path(__file__).resolve().parents[2]
CONTRACTS_DIR = REPO_ROOT / "contracts"


def test_repo_passing_checks(capsys: pytest.CaptureFixture[str]) -> None:
    """Verify all repo-passing ported Python checks succeed on the repository."""
    contract_compatibility.main(CONTRACTS_DIR)
    contracts.main(CONTRACTS_DIR)
    assert kotlin_migration_boundary.main(["--mode", "strict", "--root", str(REPO_ROOT)]) == 0
    assert kotlin_runtime_contracts.main(REPO_ROOT) == 0
    recovery_evidence.main(CONTRACTS_DIR)
    synthetic_journey.main(CONTRACTS_DIR)

    output = capsys.readouterr().out
    assert "contract compatibility checks passed" in output
    assert "contract references, schemas, and synthetic fixtures passed" in output
    assert "kotlin migration strict source closure passed" in output
    assert "kotlin runtime contract checks passed" in output
    assert "recovery evidence fixture passed" in output
    assert "synthetic journey fixture passed" in output


def test_module_cli_entrypoint_smoke() -> None:
    """Verify a ported check module runs via python -m."""
    result = subprocess.run(
        [
            sys.executable,
            "-m",
            "portal_tools.checks.kotlin_migration_boundary",
            "--mode",
            "strict",
            "--root",
            str(REPO_ROOT),
        ],
        capture_output=True,
        text=True,
        check=False,
    )
    assert result.returncode == 0
    assert "kotlin migration strict source closure passed" in result.stdout


def test_kotlin_migration_boundary_strict_rejects_java(
    tmp_path: Path,
    capsys: pytest.CaptureFixture[str],
) -> None:
    """Verify --mode strict fails closed when an in-scope Java file exists."""
    java_file = tmp_path / "services/sample-service/src/main/java/Sample.java"
    java_file.parent.mkdir(parents=True)
    java_file.write_text("class Sample {}\n", encoding="utf-8")

    with pytest.raises(SystemExit) as exc_info:
        kotlin_migration_boundary.main(["--mode", "strict", "--root", str(tmp_path)])

    assert exc_info.value.code == 1
    assert "strict mode found Java source" in capsys.readouterr().err


def test_kotlin_runtime_contracts_rejects_run_blocking(tmp_path: Path) -> None:
    """Verify unstructured coroutine usage in src/main fails."""
    kt_file = (
        tmp_path
        / "services/sample-service/src/main/kotlin/com/subhrodip/placementportal/sample/Demo.kt"
    )
    kt_file.parent.mkdir(parents=True)
    kt_file.write_text(
        "package com.subhrodip.placementportal.sample\n\nfun demo() = runBlocking {}\n",
        encoding="utf-8",
    )

    with pytest.raises(SystemExit) as exc_info:
        kotlin_runtime_contracts.main(tmp_path)

    assert "unstructured coroutine boundary 'runBlocking'" in str(exc_info.value)


def test_recovery_evidence_rejects_missing_evidence(tmp_path: Path) -> None:
    """Verify recovery_evidence fails closed when named evidence is missing."""
    contracts_dir = tmp_path / "contracts"
    fixtures_dir = contracts_dir / "fixtures"
    fixtures_dir.mkdir(parents=True)
    fixture = {
        "synthetic": True,
        "expected": {
            "boundedRecovery": True,
            "noDuplicateBusinessState": True,
            "syntheticOnly": True,
        },
        "scenarios": [
            {
                "name": name,
                "evidence": [
                    "services/sample-service/src/test/kotlin/MissingTest.kt#missingMethod"
                ],
            }
            for name in (
                "kafka-and-consumer-restart",
                "duplicate-commands-and-events",
                "poisoned-messages-and-authorized-replay",
                "database-and-object-storage-failure",
                "clamav-mailpit-and-local-payment",
                "stale-projection-recovery",
            )
        ],
    }
    (fixtures_dir / "recovery-evidence.json").write_text(
        json.dumps(fixture),
        encoding="utf-8",
    )

    with pytest.raises(SystemExit) as exc_info:
        recovery_evidence.main(contracts_dir)

    assert "missing evidence file" in str(exc_info.value)


def test_run_recovery_evidence_references_and_env_guard(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """Verify recovery test references resolve and TESTCONTAINERS_ENABLED is required."""
    grouped = run_recovery_evidence.references(REPO_ROOT)
    assert grouped

    monkeypatch.delenv("TESTCONTAINERS_ENABLED", raising=False)
    with pytest.raises(SystemExit) as exc_info:
        run_recovery_evidence.main(REPO_ROOT)

    assert "TESTCONTAINERS_ENABLED=true" in str(exc_info.value)


def test_contracts_load_yaml_rejects_aliases_and_duplicate_keys(tmp_path: Path) -> None:
    """Verify PyYAML StrictSafeLoader rejects aliases and duplicate keys."""
    alias_yaml = tmp_path / "alias.yaml"
    alias_yaml.write_text("base: &b\n  k: 1\nref: *b\n", encoding="utf-8")
    with pytest.raises(SystemExit, match="aliases are not allowed"):
        load_yaml_strict(alias_yaml)

    dup_yaml = tmp_path / "dup.yaml"
    dup_yaml.write_text("k: 1\nk: 2\n", encoding="utf-8")
    with pytest.raises(SystemExit, match="duplicate key"):
        load_yaml_strict(dup_yaml)


def test_academics_fixture_passes_valid_and_rejects_missing_evidence(tmp_path: Path) -> None:
    """Verify academics_fixture passes on valid synthetic data and fails on missing evidence."""
    contracts_dir = tmp_path / "contracts"
    fixtures_dir = contracts_dir / "fixtures"
    fixtures_dir.mkdir(parents=True)

    evidence_file = tmp_path / "services/academics/Test.kt"
    evidence_file.parent.mkdir(parents=True)
    evidence_file.write_text("fun academicJourneyTest() {}\n", encoding="utf-8")

    awarding_id = "00000000-0000-0000-0000-000000000001"
    fixture = {
        "synthetic": True,
        "awardingInstitution": {"id": awarding_id, "type": "UNIVERSITY"},
        "colleges": [
            {
                "id": "00000000-0000-0000-0000-000000000002",
                "type": "COLLEGE",
                "awardingInstitutionId": awarding_id,
            },
            {
                "id": "00000000-0000-0000-0000-000000000003",
                "type": "COLLEGE",
                "awardingInstitutionId": awarding_id,
            },
        ],
        "commands": [
            {"sequence": idx, "aggregate": agg, "name": f"cmd-{agg}"}
            for idx, agg in enumerate(academics_fixture.EXPECTED_AGGREGATES, 1)
        ],
        "eventOrdering": [
            {"sequence": idx, "type": ev, "afterAggregate": agg}
            for idx, (ev, agg) in enumerate(
                zip(academics_fixture.EXPECTED_EVENTS, academics_fixture.EXPECTED_AGGREGATES),
                1,
            )
        ],
        "scopeAssertions": [
            {"name": "inactive-curriculum", "expected": "PROBLEM_1"},
            {"name": "cross-institution-curriculum", "expected": "PROBLEM_2"},
            {"name": "cross-institution-registration", "expected": "PROBLEM_3"},
        ],
        "evidence": ["services/academics/Test.kt#academicJourneyTest"],
        "expected": {
            "syntheticOnly": True,
            "aggregateOrder": True,
            "eventOrder": True,
            "institutionScope": True,
            "universityWithTwoColleges": True,
        },
    }
    fixture_path = fixtures_dir / "academics-setup.json"
    fixture_path.write_text(json.dumps(fixture), encoding="utf-8")

    academics_fixture.main(contracts_dir)

    fixture["evidence"] = ["services/academics/Test.kt#missingSymbol"]
    fixture_path.write_text(json.dumps(fixture), encoding="utf-8")
    with pytest.raises(SystemExit) as exc_info:
        academics_fixture.main(contracts_dir)

    assert "missing named evidence" in str(exc_info.value)


def test_contract_compatibility_rejects_empty_dir(tmp_path: Path) -> None:
    """Verify contract_compatibility fails closed when no JSON schemas exist."""
    with pytest.raises(SystemExit) as exc_info:
        contract_compatibility.main(tmp_path)

    assert "no JSON Schema contracts found" in str(exc_info.value)
