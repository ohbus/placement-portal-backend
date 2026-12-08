"""Verify PostgreSQL runtime vs migration role and privilege boundaries."""

from __future__ import annotations

import argparse
import os
import subprocess
from collections.abc import Sequence

from portal_tools.delivery._common import fail, require_compose_args, run_capture

MIGRATION_DB_BOUNDARIES: tuple[tuple[str, str, str], ...] = (
    ("platform_access", "platform_access", "platform_access_migration"),
    ("admissions_student", "admissions_student", "admissions_student_migration"),
    ("academics_attendance", "academics_attendance", "academics_attendance_migration"),
    ("finance", "finance", "finance_migration"),
    ("assessment_result", "assessment_result", "assessment_result_migration"),
    ("communication", "communication", "communication_migration"),
    ("document", "document", "document_migration"),
    ("audit", "audit", "audit_migration"),
    ("analytics", "analytics", "analytics_migration"),
    ("admin", "admin", "admin_migration"),
)


def _psql_cmd(
    compose_cmd: Sequence[str],
    postgres_user: str,
    database: str,
    sql: str,
) -> list[str]:
    return [
        *compose_cmd,
        "exec",
        "-T",
        "postgres",
        "psql",
        "-U",
        postgres_user,
        "-d",
        database,
        "-v",
        "ON_ERROR_STOP=1",
        "-Atqc",
        sql,
    ]


def _expect_runtime_denied(
    compose_cmd: Sequence[str],
    postgres_user: str,
    database: str,
    runtime_role: str,
    statement: str,
) -> None:
    sql = f'begin; set local role "{runtime_role}"; {statement}; rollback;'
    result = subprocess.run(
        _psql_cmd(compose_cmd, postgres_user, database, sql),
        capture_output=True,
        text=True,
        check=False,
    )
    if result.returncode == 0:
        fail(
            f"migration boundary failed for {database}: "
            f"runtime role {runtime_role} executed {statement}"
        )
    stderr = result.stderr or ""
    stderr_lower = stderr.lower()
    if "permission denied" not in stderr_lower and "must be owner" not in stderr_lower:
        detail = stderr.strip() or f"exit code {result.returncode}"
        fail(
            f"migration boundary check errored for {database} "
            f"(runtime role {runtime_role}): {detail}"
        )


def verify_migration_boundaries(
    *,
    project: str | None = None,
    compose_file: str | None = None,
    postgres_user: str | None = None,
) -> None:
    """Verify PostgreSQL role separation, database ownership, and denied runtime DDL."""
    compose_cmd = require_compose_args(project=project, compose_file=compose_file)
    pg_user = postgres_user or os.environ.get("POSTGRES_USER") or "placement"

    for database, runtime_role, migration_role in MIGRATION_DB_BOUNDARIES:
        role_sql = (
            "select r.rolname || '|' || r.rolsuper || '|' || r.rolcreatedb || '|' || r.rolcreaterole "
            f"from pg_roles r where r.rolname in ('{runtime_role}', '{migration_role}')"
        )
        role_res = run_capture(
            _psql_cmd(compose_cmd, pg_user, "placement", role_sql),
            error_prefix=f"migration boundary query failed for {database}",
        )
        actual_roles = sorted(
            line.strip() for line in role_res.stdout.splitlines() if line.strip()
        )
        expected_roles = sorted(
            [
                f"{runtime_role}|false|false|false",
                f"{migration_role}|false|false|false",
            ]
        )
        if actual_roles != expected_roles:
            joined = "\n".join(actual_roles)
            fail(f"migration boundary failed for {database}: unexpected roles\n{joined}")

        owner_sql = (
            f"select pg_get_userbyid(datdba) from pg_database where datname = '{database}'"
        )
        owner = run_capture(
            _psql_cmd(compose_cmd, pg_user, "placement", owner_sql),
            error_prefix=f"migration boundary owner query failed for {database}",
        ).stdout.strip()
        if owner != migration_role:
            fail(
                f"migration boundary failed for {database}: "
                f"owner={owner} expected={migration_role}"
            )

        priv_sql = (
            f"select has_database_privilege('{runtime_role}', '{database}', 'CREATE') "
            f"|| '|' || has_schema_privilege('{runtime_role}', 'public', 'CREATE')"
        )
        privileges = run_capture(
            _psql_cmd(compose_cmd, pg_user, database, priv_sql),
            error_prefix=f"migration boundary privilege query failed for {database}",
        ).stdout.strip()
        if privileges != "false|false":
            fail(
                f"migration boundary failed for {database}: "
                f"runtime CREATE privileges={privileges}"
            )

        _expect_runtime_denied(
            compose_cmd,
            pg_user,
            database,
            runtime_role,
            "alter table public.flyway_schema_history add column placement_runtime_probe text",
        )

    # Audit append-only protection must not be disableable by the runtime login.
    _expect_runtime_denied(
        compose_cmd,
        pg_user,
        "audit",
        "audit",
        "alter table public.privacy_audit disable trigger privacy_audit_append_only",
    )

    print("migration boundaries passed")


def main(argv: Sequence[str] | None = None) -> int:
    """CLI entrypoint matching `verify-migration-boundaries.sh`."""
    parser = argparse.ArgumentParser(description="Verify PostgreSQL migration role boundaries.")
    parser.add_argument("--project", default=None, help="Compose project name.")
    parser.add_argument("--compose-file", default=None, help="Path to compose file.")
    parser.add_argument("--postgres-user", default=None, help="PostgreSQL superuser/login.")
    args = parser.parse_args(argv)

    verify_migration_boundaries(
        project=args.project,
        compose_file=args.compose_file,
        postgres_user=args.postgres_user,
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
