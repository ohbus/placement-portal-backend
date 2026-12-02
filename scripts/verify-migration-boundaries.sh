#!/usr/bin/env bash
set -euo pipefail

project="${COMPOSE_PROJECT_NAME:?COMPOSE_PROJECT_NAME is required}"
compose_file="${COMPOSE_FILE:-compose.yaml}"
compose=(docker compose -p "$project" -f "$compose_file")

psql() {
  "${compose[@]}" exec -T postgres psql -U "${POSTGRES_USER:-placement}" "$@"
}

services=(
  "platform_access|platform_access|platform_access_migration"
  "admissions_student|admissions_student|admissions_student_migration"
  "academics_attendance|academics_attendance|academics_attendance_migration"
  "finance|finance|finance_migration"
  "assessment_result|assessment_result|assessment_result_migration"
  "communication|communication|communication_migration"
  "document|document|document_migration"
  "audit|audit|audit_migration"
  "analytics|analytics|analytics_migration"
)

for entry in "${services[@]}"; do
  IFS='|' read -r database runtime_role migration_role <<<"$entry"
  role_row="$(psql -d placement -Atqc \
    "select r.rolname || '|' || r.rolsuper || '|' || r.rolcreatedb || '|' || r.rolcreaterole from pg_roles r where r.rolname in ('$runtime_role', '$migration_role')" | sort)"
  expected_roles="$(printf '%s\n%s\n' \
    "$runtime_role|false|false|false" "$migration_role|false|false|false" | sort)"
  [[ "$role_row" == "$expected_roles" ]] || {
    printf 'migration boundary failed for %s: unexpected roles\n%s\n' "$database" "$role_row" >&2
    exit 1
  }

  owner="$(psql -d placement -Atqc \
    "select pg_get_userbyid(datdba) from pg_database where datname = '$database'")"
  [[ "$owner" == "$migration_role" ]] || {
    printf 'migration boundary failed for %s: owner=%s expected=%s\n' "$database" "$owner" "$migration_role" >&2
    exit 1
  }

  privileges="$(psql -d "$database" -Atqc \
    "select has_database_privilege('$runtime_role', '$database', 'CREATE') || '|' || has_schema_privilege('$runtime_role', 'public', 'CREATE')")"
  [[ "$privileges" == "false|false" ]] || {
    printf 'migration boundary failed for %s: runtime CREATE privileges=%s\n' "$database" "$privileges" >&2
    exit 1
  }
done

echo "migration boundaries passed"
