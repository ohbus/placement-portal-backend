#!/usr/bin/env bash
set -euo pipefail
exec python3 /opt/portal-infra/postgres_init.py platform-access
