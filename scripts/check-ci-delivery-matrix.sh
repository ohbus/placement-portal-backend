#!/usr/bin/env bash
set -euo pipefail

repo_root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
workflow="$repo_root/.github/workflows/ci.yml"
compose="$repo_root/infra/compose/docker-compose.yml"

test -s "$workflow"
test -s "$compose"

# Keep the OCI delivery matrix aligned with the application services exposed by Compose.
python3 - "$workflow" "$compose" <<'PY'
import re
import sys
from pathlib import Path

workflow, compose = map(Path, sys.argv[1:])
workflow_text = workflow.read_text()
compose_text = compose.read_text()

# The contract gate must provision the same pinned OpenSpec CLI that local CI
# uses; otherwise a fresh runner can silently skip strict spec validation.
if "actions/setup-node@v4" not in workflow_text:
    raise SystemExit("CI contract gate is missing Node setup for OpenSpec")
if not re.search(
    r"npm install --global --no-fund --no-audit @fission-ai/openspec@1\.15\.0",
    workflow_text,
):
    raise SystemExit("CI contract gate is missing pinned OpenSpec installation")

matrix = re.search(r"artifact:\n(?P<body>(?:\s+- .+\n)+)", workflow_text)
if not matrix:
    raise SystemExit("delivery matrix is missing")
artifacts = {
    line.strip()[2:]
    for line in matrix.group("body").splitlines()
    if line.strip().startswith("- ")
}
compose_services = set(re.findall(r"^  ([a-z0-9][a-z0-9-]*):\s*$", compose_text, re.MULTILINE))
expected = {
    "gateway-service",
    "platform-access-service",
    "admissions-student-service",
    "academics-attendance-service",
    "finance-service",
    "assessment-result-service",
    "communication-service",
    "document-service",
    "audit-service",
    "analytics-service",
    "admin-service",
}
missing = sorted(expected - artifacts)
if missing:
    raise SystemExit(f"CI delivery matrix is missing services: {', '.join(missing)}")
missing_compose = sorted(expected - compose_services)
if missing_compose:
    raise SystemExit(f"Compose is missing services expected by CI: {', '.join(missing_compose)}")
print(f"CI delivery matrix passed: {len(expected)} service OCI artifacts plus JVM/admin UI entries")
PY
