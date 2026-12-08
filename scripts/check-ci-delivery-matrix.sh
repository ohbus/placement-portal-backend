#!/usr/bin/env bash
set -euo pipefail

repo_root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
workflow="$repo_root/.github/workflows/ci.yml"
compose="$repo_root/infra/compose/docker-compose.yml"
native_dockerfile="$repo_root/infra/docker/native-service.Dockerfile"

test -s "$workflow"
test -s "$compose"
test -s "$native_dockerfile"

# Keep the OCI delivery matrix aligned with the application services exposed by Compose.
python3 - "$workflow" "$compose" "$native_dockerfile" <<'PY'
import re
import sys
from pathlib import Path

workflow, compose, native_dockerfile = map(Path, sys.argv[1:])
workflow_text = workflow.read_text()
compose_text = compose.read_text()
native_dockerfile_text = native_dockerfile.read_text()

# The contract gate must provision the same pinned OpenSpec CLI that local CI
# uses; otherwise a fresh runner can silently skip strict spec validation.
if "actions/setup-node@v4" not in workflow_text:
    raise SystemExit("CI contract gate is missing Node setup for OpenSpec")
if not re.search(
    r"npm install --global --no-fund --no-audit @fission-ai/openspec@1\.15\.0",
    workflow_text,
):
    raise SystemExit("CI contract gate is missing pinned OpenSpec installation")
if workflow_text.count("sudo apt-get install --no-install-recommends -y ripgrep") < 2:
    raise SystemExit("CI jobs running repository checks must install ripgrep")
if workflow_text.count("GRADLE_OPTS: -Dorg.gradle.parallel=false -Dorg.gradle.workers.max=1 -Djunit.jupiter.execution.parallel.enabled=false") < 2:
    raise SystemExit("CI Gradle jobs must serialize workers and JUnit for bounded Testcontainers resources")
if "max-parallel: 1" not in workflow_text:
    raise SystemExit("native CI matrix must serialize low-resource architecture builds")
if "timeout-minutes: 45" not in workflow_text:
    raise SystemExit("native CI matrix must bound each low-resource job")
if "arch: [amd64, arm64]" not in workflow_text or "ubuntu-24.04-arm" not in workflow_text:
    raise SystemExit("native CI matrix must cover amd64 and arm64 runners")
if "infra/docker/native-service.Dockerfile" not in workflow_text:
    raise SystemExit("native CI matrix is missing native OCI image packaging")
if "verify-native-container.sh" not in workflow_text:
    raise SystemExit("native CI matrix is missing bounded container startup verification")
if "HEALTHCHECK --interval=5s --timeout=3s --retries=6 CMD kill -0 1" not in native_dockerfile_text:
    raise SystemExit("native OCI Dockerfile must use a portable bounded liveness healthcheck")
if 'verify-native-artifact.sh "${{ matrix.service }}" "services/${{ matrix.service }}/build/native/nativeCompile/${{ matrix.service }}" "${{ matrix.arch }}"' not in workflow_text:
    raise SystemExit("native CI matrix is missing architecture-specific executable verification")
if 'mkdir -p "native-staging/${{ matrix.service }}"' not in workflow_text or '"native-staging/${{ matrix.service }}/${{ matrix.service }}"' not in workflow_text:
    raise SystemExit("native CI matrix must stage verified executables outside ignored build paths")
if '--build-arg NATIVE_BINARY="native-staging/${{ matrix.service }}/${{ matrix.service }}"' not in workflow_text:
    raise SystemExit("native OCI build must receive the staged executable path")
if 'run: rm -rf "native-staging/${{ matrix.service }}"' not in workflow_text:
    raise SystemExit("native CI matrix must always remove temporary executable staging")
if 'sha256sum' not in workflow_text or 'native-checksum-${{ matrix.service }}-${{ matrix.arch }}.sha256' not in workflow_text:
    raise SystemExit("native CI matrix is missing executable checksum evidence")
if "ARG NATIVE_BINARY" not in native_dockerfile_text or 'COPY "${NATIVE_BINARY}" "/app/bin/${SERVICE}"' not in native_dockerfile_text:
    raise SystemExit("native OCI Dockerfile must copy the CI-provided staged executable")
if "needs: [contract-and-structure, delivery-evidence, native-evidence]" not in workflow_text:
    raise SystemExit("recovery evidence must wait for delivery and native matrices")
if "needs: [contract-and-structure, delivery-evidence, native-evidence, recovery-evidence]" not in workflow_text:
    raise SystemExit("full verification must wait for recovery evidence")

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
