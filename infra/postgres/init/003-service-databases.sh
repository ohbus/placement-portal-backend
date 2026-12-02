#!/usr/bin/env bash
set -euo pipefail

# Every application database has a schema owner used only by the one-shot
# migration container and a separate least-privilege runtime login.
create_service_database() {
  local database="$1"
  local runtime_role="$2"
  local migration_role="$3"
  local password_variable="$4"
  local runtime_password_variable="$5"
  local migration_password="${!password_variable:-example-only-change-me}"
  local runtime_password="${!runtime_password_variable:-example-only-change-me}"

  if ! psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" -tAc \
    "select 1 from pg_roles where rolname = '$migration_role'" | grep -q 1; then
    psql -v ON_ERROR_STOP=1 -v migration_password="$migration_password" --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<SQL
create role $migration_role login password :'migration_password' nosuperuser nocreatedb nocreaterole;
SQL
  fi
  if ! psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" -tAc \
    "select 1 from pg_roles where rolname = '$runtime_role'" | grep -q 1; then
    psql -v ON_ERROR_STOP=1 -v runtime_password="$runtime_password" --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<SQL
create role $runtime_role login password :'runtime_password' nosuperuser nocreatedb nocreaterole;
SQL
  fi
  if ! psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" -tAc \
    "select 1 from pg_database where datname = '$database'" | grep -q 1; then
    psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
      -c "create database $database owner $migration_role"
  fi
  psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$database" <<SQL
create extension if not exists pg_stat_statements;
revoke create on schema public from public;
grant connect on database $database to $runtime_role;
grant usage on schema public to $runtime_role;
SQL
}

if [[ "${1:-}" == admin ]]; then
  create_service_database admin admin admin_migration ADMIN_DB_PASSWORD ADMIN_RUNTIME_DB_PASSWORD
  psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname admin \
    -c "revoke connect on database admin from public"
  exit 0
fi

create_service_database admissions_student admissions_student admissions_student_migration ADMISSIONS_DB_PASSWORD ADMISSIONS_RUNTIME_DB_PASSWORD
create_service_database academics_attendance academics_attendance academics_attendance_migration ACADEMICS_DB_PASSWORD ACADEMICS_RUNTIME_DB_PASSWORD
create_service_database finance finance finance_migration FINANCE_DB_PASSWORD FINANCE_RUNTIME_DB_PASSWORD
create_service_database assessment_result assessment_result assessment_result_migration ASSESSMENT_DB_PASSWORD ASSESSMENT_RUNTIME_DB_PASSWORD
create_service_database communication communication communication_migration COMMUNICATION_DB_PASSWORD COMMUNICATION_RUNTIME_DB_PASSWORD
create_service_database document document document_migration DOCUMENT_DB_PASSWORD DOCUMENT_RUNTIME_DB_PASSWORD
create_service_database audit audit audit_migration AUDIT_DB_PASSWORD AUDIT_RUNTIME_DB_PASSWORD
create_service_database analytics analytics analytics_migration ANALYTICS_DB_PASSWORD ANALYTICS_RUNTIME_DB_PASSWORD
