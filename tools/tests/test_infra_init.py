"""Unit and negative tests for portal_tools.infra init scripts."""

from __future__ import annotations

import subprocess
import sys
from typing import Any

import pytest

from portal_tools.checks._common import default_repo_root
from portal_tools.infra import kafka_init, minio_init, postgres_init

REPO_ROOT = default_repo_root()
INFRA_PKG_DIR = REPO_ROOT / "tools" / "src" / "portal_tools" / "infra"


# ---------------------------------------------------------------------------
# Standalone & module CLI invocation
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("script_name", "module_name"),
    [
        ("postgres_init.py", "portal_tools.infra.postgres_init"),
        ("kafka_init.py", "portal_tools.infra.kafka_init"),
        ("minio_init.py", "portal_tools.infra.minio_init"),
    ],
)
def test_infra_scripts_run_standalone_and_as_module(script_name: str, module_name: str) -> None:
    """Each infra init script runs both standalone and via python -m."""
    standalone = subprocess.run(
        [sys.executable, str(INFRA_PKG_DIR / script_name), "--help"],
        capture_output=True,
        text=True,
        check=False,
    )
    assert standalone.returncode == 0, standalone.stderr

    as_module = subprocess.run(
        [sys.executable, "-m", module_name, "--help"],
        capture_output=True,
        text=True,
        check=False,
    )
    assert as_module.returncode == 0, as_module.stderr


# ---------------------------------------------------------------------------
# postgres_init tests
# ---------------------------------------------------------------------------


def test_postgres_init_fresh_platform_access_uses_parameterized_passwords(
    monkeypatch: Any,
) -> None:
    """Fresh platform-access initialization creates roles/db with -v password_var."""
    calls: list[tuple[list[str], str | None]] = []

    def fake_run(cmd: list[str], **kwargs: Any) -> subprocess.CompletedProcess[str]:
        calls.append((cmd, kwargs.get("input")))
        if "-tAc" in cmd:
            return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="", stderr="")
        return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="", stderr="")

    monkeypatch.setattr(subprocess, "run", fake_run)
    monkeypatch.setenv("POSTGRES_USER", "placement")
    monkeypatch.setenv("POSTGRES_DB", "placement")
    monkeypatch.setenv("PLATFORM_ACCESS_DB_PASSWORD", "secret'rt;pw")
    monkeypatch.setenv("PLATFORM_ACCESS_MIGRATION_DB_PASSWORD", "secret'mig;pw")

    assert postgres_init.main(["platform-access"]) == 0

    create_role_calls = [
        (cmd, sql) for cmd, sql in calls if sql and "create role" in sql
    ]
    assert len(create_role_calls) == 2
    for cmd, sql in create_role_calls:
        assert any(arg.startswith("password_var=") for arg in cmd)
        assert ":'password_var'" in sql
        assert "nosuperuser nocreatedb nocreaterole" in sql
        assert "secret'rt;pw" not in sql
        assert "secret'mig;pw" not in sql

    db_create_calls = [sql for _cmd, sql in calls if sql and "create database platform_access" in sql]
    assert len(db_create_calls) == 1
    assert "owner platform_access_migration" in db_create_calls[0]

    grant_calls = [sql for _cmd, sql in calls if sql and "pg_stat_statements" in sql]
    assert len(grant_calls) == 1
    assert "revoke create on schema public from public" in grant_calls[0]
    assert "grant connect on database platform_access to platform_access" in grant_calls[0]
    assert "grant usage on schema public to platform_access" in grant_calls[0]


def test_postgres_init_idempotent_when_roles_and_databases_exist(monkeypatch: Any) -> None:
    """Existing roles and databases skip CREATE statements but still apply grants."""
    calls: list[tuple[list[str], str | None]] = []

    def fake_run(cmd: list[str], **kwargs: Any) -> subprocess.CompletedProcess[str]:
        calls.append((cmd, kwargs.get("input")))
        if "-tAc" in cmd:
            return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="1\n", stderr="")
        return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="", stderr="")

    monkeypatch.setattr(subprocess, "run", fake_run)
    monkeypatch.setenv("POSTGRES_USER", "placement")
    monkeypatch.setenv("POSTGRES_DB", "placement")

    assert postgres_init.main(["services"]) == 0

    executed_sql = [sql for _cmd, sql in calls if sql is not None]
    assert not any("create role" in sql for sql in executed_sql)
    assert not any("create database" in sql for sql in executed_sql)
    assert len(executed_sql) == len(postgres_init.SERVICE_DATABASES)


def test_postgres_init_admin_revokes_public_connect(monkeypatch: Any) -> None:
    """Admin mode revokes CONNECT on database admin from public."""
    calls: list[tuple[list[str], str | None]] = []

    def fake_run(cmd: list[str], **kwargs: Any) -> subprocess.CompletedProcess[str]:
        calls.append((cmd, kwargs.get("input")))
        if "-tAc" in cmd:
            return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="", stderr="")
        return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="", stderr="")

    monkeypatch.setattr(subprocess, "run", fake_run)
    monkeypatch.setenv("POSTGRES_USER", "placement")
    monkeypatch.setenv("POSTGRES_DB", "placement")

    assert postgres_init.main(["admin"]) == 0

    admin_revokes = [
        (cmd, sql)
        for cmd, sql in calls
        if sql and "revoke connect on database admin from public" in sql
    ]
    assert len(admin_revokes) == 1
    assert admin_revokes[0][0][admin_revokes[0][0].index("--dbname") + 1] == "admin"


@pytest.mark.parametrize(
    "bad_name",
    [
        "",
        "Admin",
        "bad-name",
        "bad; drop table users;--",
        "bad name",
        "bad'quote",
    ],
)
def test_postgres_init_rejects_unsafe_identifiers(bad_name: str, monkeypatch: Any) -> None:
    """Unsafe database or role names fail closed without invoking psql."""
    invoked = False

    def fake_run(*_args: Any, **_kwargs: Any) -> subprocess.CompletedProcess[str]:
        nonlocal invoked
        invoked = True
        return subprocess.CompletedProcess(args=[], returncode=0, stdout="", stderr="")

    monkeypatch.setattr(subprocess, "run", fake_run)
    with pytest.raises(ValueError, match="unsafe"):
        postgres_init.create_service_database(
            "placement",
            "placement",
            bad_name,
            "valid_role",
            "valid_mig",
            "MIG_PW",
            "RT_PW",
        )
    assert not invoked


def test_postgres_init_fails_closed_without_postgres_env(monkeypatch: Any) -> None:
    """Missing POSTGRES_USER or POSTGRES_DB returns non-zero exit code."""
    monkeypatch.delenv("POSTGRES_USER", raising=False)
    monkeypatch.setenv("POSTGRES_DB", "placement")
    assert postgres_init.main(["admin"]) == 1

    monkeypatch.setenv("POSTGRES_USER", "placement")
    monkeypatch.delenv("POSTGRES_DB", raising=False)
    assert postgres_init.main(["admin"]) == 1


def test_postgres_init_redacts_secrets_on_subprocess_failure(
    monkeypatch: Any, capsys: Any
) -> None:
    """CalledProcessError stderr reports executable and returncode without password args."""

    def fake_run(cmd: list[str], **_kwargs: Any) -> subprocess.CompletedProcess[str]:
        if "-tAc" in cmd:
            return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="", stderr="")
        raise subprocess.CalledProcessError(returncode=2, cmd=cmd)

    monkeypatch.setattr(subprocess, "run", fake_run)
    monkeypatch.setenv("POSTGRES_USER", "placement")
    monkeypatch.setenv("POSTGRES_DB", "placement")
    monkeypatch.setenv("ADMIN_DB_PASSWORD", "super-secret-mig-pw")

    assert postgres_init.main(["admin"]) == 1
    captured = capsys.readouterr()
    assert "psql failed with exit code 2" in captured.err
    assert "super-secret-mig-pw" not in captured.err
    assert "password_var=" not in captured.err


# ---------------------------------------------------------------------------
# kafka_init tests
# ---------------------------------------------------------------------------


def test_kafka_init_creates_all_20_topics(monkeypatch: Any) -> None:
    """kafka_init creates all 20 topics with expected flags."""
    commands: list[list[str]] = []

    def fake_run(cmd: list[str], **_kwargs: Any) -> subprocess.CompletedProcess[str]:
        commands.append(cmd)
        return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="", stderr="")

    monkeypatch.setattr(subprocess, "run", fake_run)
    assert kafka_init.main([]) == 0
    assert len(commands) == 20
    assert len(kafka_init.TOPICS) == 20
    for cmd, topic in zip(commands, kafka_init.TOPICS, strict=True):
        assert cmd == [
            "/opt/kafka/bin/kafka-topics.sh",
            "--bootstrap-server",
            "kafka:9092",
            "--create",
            "--if-not-exists",
            "--topic",
            topic,
            "--partitions",
            "3",
            "--replication-factor",
            "1",
        ]


def test_kafka_init_propagates_subprocess_failure(monkeypatch: Any) -> None:
    """Subprocess failure during topic creation returns exit code 1."""

    def fake_run(cmd: list[str], **_kwargs: Any) -> subprocess.CompletedProcess[str]:
        raise subprocess.CalledProcessError(returncode=1, cmd=cmd)

    monkeypatch.setattr(subprocess, "run", fake_run)
    assert kafka_init.main([]) == 1


# ---------------------------------------------------------------------------
# minio_init tests
# ---------------------------------------------------------------------------


def test_minio_init_fails_closed_on_missing_env(monkeypatch: Any) -> None:
    """Missing or empty MINIO_ROOT_USER or MINIO_ROOT_PASSWORD returns exit code 1."""
    monkeypatch.delenv("MINIO_ROOT_USER", raising=False)
    monkeypatch.setenv("MINIO_ROOT_PASSWORD", "secret")
    assert minio_init.main([]) == 1

    monkeypatch.setenv("MINIO_ROOT_USER", "minioadmin")
    monkeypatch.setenv("MINIO_ROOT_PASSWORD", "   ")
    assert minio_init.main([]) == 1


def test_minio_init_configures_alias_and_private_buckets(monkeypatch: Any) -> None:
    """minio_init sets alias, creates both buckets idempotently, and sets anonymous none."""
    commands: list[list[str]] = []

    def fake_run(cmd: list[str], **_kwargs: Any) -> subprocess.CompletedProcess[str]:
        commands.append(cmd)
        return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="", stderr="")

    monkeypatch.setattr(subprocess, "run", fake_run)
    monkeypatch.setenv("MINIO_ROOT_USER", "minioadmin")
    monkeypatch.setenv("MINIO_ROOT_PASSWORD", "minio-pass")

    assert minio_init.main([]) == 0
    assert commands == [
        ["mc", "alias", "set", "local", "http://minio:9000", "minioadmin", "minio-pass"],
        ["mc", "mb", "--ignore-existing", "local/portal-documents"],
        ["mc", "mb", "--ignore-existing", "local/portal-exports"],
        ["mc", "anonymous", "set", "none", "local/portal-documents"],
        ["mc", "anonymous", "set", "none", "local/portal-exports"],
    ]


def test_minio_init_propagates_subprocess_failure(monkeypatch: Any, capsys: Any) -> None:
    """Subprocess failure during mc invocation returns exit code 1 without leaking secrets."""

    def fake_run(cmd: list[str], **_kwargs: Any) -> subprocess.CompletedProcess[str]:
        raise subprocess.CalledProcessError(returncode=3, cmd=cmd)

    monkeypatch.setattr(subprocess, "run", fake_run)
    monkeypatch.setenv("MINIO_ROOT_USER", "minioadmin")
    monkeypatch.setenv("MINIO_ROOT_PASSWORD", "super-secret-minio-pw")
    assert minio_init.main([]) == 1
    captured = capsys.readouterr()
    assert "mc failed with exit code 3" in captured.err
    assert "super-secret-minio-pw" not in captured.err
