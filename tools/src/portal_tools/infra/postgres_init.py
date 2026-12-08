"""Initialize PostgreSQL roles, extensions, and databases for local Compose."""

from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
from collections.abc import Sequence

_IDENTIFIER_RE = re.compile(r"^[a-z0-9_]+$")

# (database, runtime_role, migration_role, migration_pw_env, runtime_pw_env)
SERVICE_DATABASES: tuple[tuple[str, str, str, str, str], ...] = (
    (
        "admissions_student",
        "admissions_student",
        "admissions_student_migration",
        "ADMISSIONS_DB_PASSWORD",
        "ADMISSIONS_RUNTIME_DB_PASSWORD",
    ),
    (
        "academics_attendance",
        "academics_attendance",
        "academics_attendance_migration",
        "ACADEMICS_DB_PASSWORD",
        "ACADEMICS_RUNTIME_DB_PASSWORD",
    ),
    (
        "finance",
        "finance",
        "finance_migration",
        "FINANCE_DB_PASSWORD",
        "FINANCE_RUNTIME_DB_PASSWORD",
    ),
    (
        "assessment_result",
        "assessment_result",
        "assessment_result_migration",
        "ASSESSMENT_DB_PASSWORD",
        "ASSESSMENT_RUNTIME_DB_PASSWORD",
    ),
    (
        "communication",
        "communication",
        "communication_migration",
        "COMMUNICATION_DB_PASSWORD",
        "COMMUNICATION_RUNTIME_DB_PASSWORD",
    ),
    (
        "document",
        "document",
        "document_migration",
        "DOCUMENT_DB_PASSWORD",
        "DOCUMENT_RUNTIME_DB_PASSWORD",
    ),
    (
        "audit",
        "audit",
        "audit_migration",
        "AUDIT_DB_PASSWORD",
        "AUDIT_RUNTIME_DB_PASSWORD",
    ),
    (
        "analytics",
        "analytics",
        "analytics_migration",
        "ANALYTICS_DB_PASSWORD",
        "ANALYTICS_RUNTIME_DB_PASSWORD",
    ),
)

ADMIN_DATABASE = (
    "admin",
    "admin",
    "admin_migration",
    "ADMIN_DB_PASSWORD",
    "ADMIN_RUNTIME_DB_PASSWORD",
)


def validate_identifier(name: str, *, kind: str = "identifier") -> str:
    """Validate that a PostgreSQL database or role name matches ^[a-z0-9_]+$."""
    if not _IDENTIFIER_RE.fullmatch(name):
        raise ValueError(f"unsafe {kind}: {name!r} (expected ^[a-z0-9_]+$)")
    return name


def _require_env(name: str) -> str:
    value = os.environ.get(name, "").strip()
    if not value:
        raise RuntimeError(f"required environment variable is missing or empty: {name}")
    return value


def _psql_scalar(pg_user: str, pg_db: str, sql: str) -> str:
    result = subprocess.run(
        [
            "psql",
            "-v",
            "ON_ERROR_STOP=1",
            "--username",
            pg_user,
            "--dbname",
            pg_db,
            "-tAc",
            sql,
        ],
        capture_output=True,
        text=True,
        check=True,
    )
    return result.stdout.strip()


def _psql_exec(
    pg_user: str,
    pg_db: str,
    sql: str,
    *,
    variables: dict[str, str] | None = None,
) -> None:
    cmd = ["psql", "-v", "ON_ERROR_STOP=1"]
    for key, value in (variables or {}).items():
        validate_identifier(key, kind="psql variable")
        cmd.extend(["-v", f"{key}={value}"])
    cmd.extend(["--username", pg_user, "--dbname", pg_db])
    subprocess.run(cmd, input=sql, text=True, check=True)


def _role_exists(pg_user: str, pg_db: str, role: str) -> bool:
    validate_identifier(role, kind="role")
    return _psql_scalar(pg_user, pg_db, f"select 1 from pg_roles where rolname = '{role}'") == "1"


def _database_exists(pg_user: str, pg_db: str, database: str) -> bool:
    validate_identifier(database, kind="database")
    return (
        _psql_scalar(pg_user, pg_db, f"select 1 from pg_database where datname = '{database}'")
        == "1"
    )


def _ensure_role(pg_user: str, pg_db: str, role: str, password: str) -> None:
    validate_identifier(role, kind="role")
    if _role_exists(pg_user, pg_db, role):
        return
    _psql_exec(
        pg_user,
        pg_db,
        f"create role {role} login password :'password_var' nosuperuser nocreatedb nocreaterole;\n",
        variables={"password_var": password},
    )


def _ensure_database(pg_user: str, pg_db: str, database: str, owner_role: str) -> None:
    validate_identifier(database, kind="database")
    validate_identifier(owner_role, kind="owner role")
    if _database_exists(pg_user, pg_db, database):
        return
    _psql_exec(pg_user, pg_db, f"create database {database} owner {owner_role};\n")


def _configure_database_grants(pg_user: str, database: str, runtime_role: str) -> None:
    validate_identifier(database, kind="database")
    validate_identifier(runtime_role, kind="runtime role")
    _psql_exec(
        pg_user,
        database,
        (
            "create extension if not exists pg_stat_statements;\n"
            "revoke create on schema public from public;\n"
            f"grant connect on database {database} to {runtime_role};\n"
            f"grant usage on schema public to {runtime_role};\n"
        ),
    )


def create_service_database(
    pg_user: str,
    pg_db: str,
    database: str,
    runtime_role: str,
    migration_role: str,
    migration_pw_env: str,
    runtime_pw_env: str,
) -> None:
    """Create migration/runtime roles, database, extensions, and least-privilege grants."""
    validate_identifier(database, kind="database")
    validate_identifier(runtime_role, kind="runtime role")
    validate_identifier(migration_role, kind="migration role")

    migration_password = os.environ.get(migration_pw_env) or "example-only-change-me"
    runtime_password = os.environ.get(runtime_pw_env) or "example-only-change-me"

    _ensure_role(pg_user, pg_db, migration_role, migration_password)
    _ensure_role(pg_user, pg_db, runtime_role, runtime_password)
    _ensure_database(pg_user, pg_db, database, migration_role)
    _configure_database_grants(pg_user, database, runtime_role)


def init_platform_access(pg_user: str, pg_db: str) -> None:
    """Initialize platform_access roles, database, and least-privilege grants."""
    platform_password = os.environ.get("PLATFORM_ACCESS_DB_PASSWORD") or "example-only-change-me"
    migration_password = (
        os.environ.get("PLATFORM_ACCESS_MIGRATION_DB_PASSWORD") or platform_password
    )

    _ensure_role(pg_user, pg_db, "platform_access_migration", migration_password)
    _ensure_role(pg_user, pg_db, "platform_access", platform_password)
    _ensure_database(pg_user, pg_db, "platform_access", "platform_access_migration")
    _configure_database_grants(pg_user, "platform_access", "platform_access")


def init_services(pg_user: str, pg_db: str) -> None:
    """Initialize all core service databases."""
    for spec in SERVICE_DATABASES:
        create_service_database(pg_user, pg_db, *spec)


def init_admin(pg_user: str, pg_db: str) -> None:
    """Initialize the admin database and revoke public connect."""
    create_service_database(pg_user, pg_db, *ADMIN_DATABASE)
    _psql_exec(pg_user, "admin", "revoke connect on database admin from public;\n")


def main(argv: Sequence[str] | None = None) -> int:
    """CLI entrypoint for PostgreSQL database initialization."""
    parser = argparse.ArgumentParser(description="Initialize PostgreSQL databases and roles.")
    parser.add_argument(
        "mode",
        choices=("platform-access", "services", "admin"),
        help="Initialization target.",
    )
    args = parser.parse_args(argv)

    try:
        pg_user = _require_env("POSTGRES_USER")
        pg_db = _require_env("POSTGRES_DB")
        if args.mode == "platform-access":
            init_platform_access(pg_user, pg_db)
        elif args.mode == "services":
            init_services(pg_user, pg_db)
        else:
            init_admin(pg_user, pg_db)
    except subprocess.CalledProcessError as exc:
        cmd_name = exc.cmd[0] if isinstance(exc.cmd, (list, tuple)) and exc.cmd else "subprocess"
        print(f"ERROR: {cmd_name} failed with exit code {exc.returncode}", file=sys.stderr)
        return 1
    except (OSError, ValueError, RuntimeError) as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
