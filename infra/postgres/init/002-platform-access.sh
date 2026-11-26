#!/usr/bin/env bash
set -euo pipefail

platform_password="${PLATFORM_ACCESS_DB_PASSWORD:-example-only-change-me}"

if ! psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" -tAc "select 1 from pg_roles where rolname = 'platform_access'" | grep -q 1; then
  psql -v ON_ERROR_STOP=1 -v platform_password="$platform_password" --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<'SQL'
create role platform_access login password :'platform_password';
SQL
fi

if ! psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" -tAc "select 1 from pg_database where datname = 'platform_access'" | grep -q 1; then
  psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
    -c "create database platform_access owner platform_access"
fi

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname platform_access \
  -c "create extension if not exists pg_stat_statements"
