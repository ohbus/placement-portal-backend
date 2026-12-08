"""Port of scripts/check-ci-delivery-matrix.sh using PyYAML SafeLoader."""

from __future__ import annotations

import re
from pathlib import Path

from portal_tools.checks._common import default_repo_root, dig, load_yaml_strict

EXPECTED_SERVICES = frozenset(
    {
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
)


def _require_non_empty(path: Path) -> str:
    if not path.is_file() or path.stat().st_size == 0:
        raise SystemExit(f"missing or empty required file: {path}")
    return path.read_text(encoding="utf-8")


def run(repo_root: Path) -> None:
    """Validate CI workflow delivery/native matrices against Compose and Dockerfile."""
    workflow = repo_root / ".github/workflows/ci.yml"
    compose = repo_root / "infra/compose/docker-compose.yml"
    native_dockerfile = repo_root / "infra/docker/native-service.Dockerfile"

    workflow_text = _require_non_empty(workflow)
    _require_non_empty(compose)
    native_dockerfile_text = _require_non_empty(native_dockerfile)

    workflow_data = load_yaml_strict(workflow)
    compose_data = load_yaml_strict(compose)

    if "actions/setup-node@v4" not in workflow_text:
        raise SystemExit("CI contract gate is missing Node setup for OpenSpec")
    if not re.search(
        r"npm install --global --no-fund --no-audit @fission-ai/openspec@1\.15\.0",
        workflow_text,
    ):
        raise SystemExit("CI contract gate is missing pinned OpenSpec installation")
    if workflow_text.count("sudo apt-get install --no-install-recommends -y ripgrep") < 2:
        raise SystemExit("CI jobs running repository checks must install ripgrep")
    if (
        workflow_text.count(
            "GRADLE_OPTS: -Dorg.gradle.parallel=false -Dorg.gradle.workers.max=1 "
            "-Djunit.jupiter.execution.parallel.enabled=false"
        )
        < 2
    ):
        raise SystemExit(
            "CI Gradle jobs must serialize workers and JUnit for bounded Testcontainers resources"
        )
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
    if (
        "HEALTHCHECK --interval=5s --timeout=3s --retries=6 CMD kill -0 1"
        not in native_dockerfile_text
    ):
        raise SystemExit(
            "native OCI Dockerfile must use a portable bounded liveness healthcheck"
        )
    if (
        'verify-native-artifact.sh "${{ matrix.service }}" '
        '"services/${{ matrix.service }}/build/native/nativeCompile/${{ matrix.service }}" '
        '"${{ matrix.arch }}"'
    ) not in workflow_text:
        raise SystemExit(
            "native CI matrix is missing architecture-specific executable verification"
        )
    if (
        'mkdir -p "native-staging/${{ matrix.service }}"' not in workflow_text
        or '"native-staging/${{ matrix.service }}/${{ matrix.service }}"' not in workflow_text
    ):
        raise SystemExit(
            "native CI matrix must stage verified executables outside ignored build paths"
        )
    if (
        '--build-arg NATIVE_BINARY="native-staging/${{ matrix.service }}/${{ matrix.service }}"'
        not in workflow_text
    ):
        raise SystemExit("native OCI build must receive the staged executable path")
    if 'run: rm -rf "native-staging/${{ matrix.service }}"' not in workflow_text:
        raise SystemExit("native CI matrix must always remove temporary executable staging")
    if (
        "sha256sum" not in workflow_text
        or "native-checksum-${{ matrix.service }}-${{ matrix.arch }}.sha256" not in workflow_text
    ):
        raise SystemExit("native CI matrix is missing executable checksum evidence")
    if (
        "ARG NATIVE_BINARY" not in native_dockerfile_text
        or 'COPY "${NATIVE_BINARY}" "/app/bin/${SERVICE}"' not in native_dockerfile_text
    ):
        raise SystemExit("native OCI Dockerfile must copy the CI-provided staged executable")
    if "needs: [contract-and-structure, delivery-evidence, native-evidence]" not in workflow_text:
        raise SystemExit("recovery evidence must wait for delivery and native matrices")
    if (
        "needs: [contract-and-structure, delivery-evidence, native-evidence, recovery-evidence]"
        not in workflow_text
    ):
        raise SystemExit("full verification must wait for recovery evidence")

    artifacts_raw = dig(workflow_data, "jobs", "delivery-evidence", "strategy", "matrix", "artifact")
    if not isinstance(artifacts_raw, list) or not artifacts_raw:
        raise SystemExit("delivery matrix is missing")
    artifacts = {str(item) for item in artifacts_raw}

    compose_services_raw = compose_data.get("services") if isinstance(compose_data, dict) else None
    compose_services = (
        set(compose_services_raw.keys()) if isinstance(compose_services_raw, dict) else set()
    )

    missing = sorted(EXPECTED_SERVICES - artifacts)
    if missing:
        raise SystemExit(f"CI delivery matrix is missing services: {', '.join(missing)}")
    missing_compose = sorted(EXPECTED_SERVICES - compose_services)
    if missing_compose:
        raise SystemExit(
            f"Compose is missing services expected by CI: {', '.join(missing_compose)}"
        )

    print(
        f"CI delivery matrix passed: {len(EXPECTED_SERVICES)} service OCI artifacts "
        "plus JVM/admin UI entries"
    )


def main(argv: list[str] | None = None) -> int:
    _ = argv
    run(default_repo_root())
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
