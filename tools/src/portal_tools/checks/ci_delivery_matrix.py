"""Port of scripts/check-ci-delivery-matrix.sh using PyYAML SafeLoader."""

from __future__ import annotations

import re
from pathlib import Path

from portal_tools.checks._common import default_repo_root, dig, load_yaml_strict
from portal_tools.delivery._common import APP_SERVICES

EXPECTED_SERVICES = frozenset(APP_SERVICES)


def _parse_shell_arrays(step_text: str) -> dict[str, set[str]]:
    arrays: dict[str, set[str]] = {}
    pattern = re.compile(r"(?ms)^\s*(APP_SERVICES|MIGRATION_SERVICES|INFRA_SERVICES)\s*=\(\s*(.*?)\s*\)")
    for name, contents in pattern.findall(step_text):
        arrays[name] = set(contents.split())
    return arrays


def _require_non_empty(path: Path) -> str:
    if not path.is_file() or path.stat().st_size == 0:
        raise SystemExit(f"missing or empty required file: {path}")
    return path.read_text(encoding="utf-8")


def run(repo_root: Path) -> None:
    """Validate CI workflow delivery/native matrices against Compose and Dockerfile."""
    # _reusable-ci.yml holds all job implementations; ci.yml/ci-pr.yml/ci-branch.yml are callers
    reusable = repo_root / ".github/workflows/_reusable-ci.yml"
    ci_pr = repo_root / ".github/workflows/ci-pr.yml"
    compose = repo_root / "infra/compose/docker-compose.yml"
    native_dockerfile = repo_root / "infra/docker/native-service.Dockerfile"

    workflow_text = _require_non_empty(reusable)
    _require_non_empty(ci_pr)
    ci_pr_data = load_yaml_strict(ci_pr)
    _require_non_empty(compose)
    native_dockerfile_text = _require_non_empty(native_dockerfile)

    workflow_data = load_yaml_strict(reusable)
    compose_data = load_yaml_strict(compose)

    jvm_build_start = "      - name: Build all JVM Distroless OCI images"
    jvm_build_end = "      - name: Verify OCI artifacts"
    try:
        jvm_build_step = workflow_text.split(jvm_build_start, 1)[1].split(jvm_build_end, 1)[0]
    except IndexError:
        raise SystemExit("JVM OCI workflow is missing the bounded Compose build step") from None
    if 'docker compose -p ci-oci -f compose.yaml --profile app build "$svc"' not in jvm_build_step:
        raise SystemExit("JVM OCI workflow must build services in the ci-oci Compose project")
    package_step_start = "      - name: Verify Docker package artifacts"
    package_step_end = "      - name: Trivy OCI scan"
    try:
        package_step = workflow_text.split(package_step_start, 1)[1].split(package_step_end, 1)[0]
    except IndexError:
        raise SystemExit("JVM OCI workflow is missing the bounded Docker package verification step") from None
    if "COMPOSE_PROJECT_NAME: ci-oci" not in package_step:
        raise SystemExit("JVM OCI package verification must set COMPOSE_PROJECT_NAME=ci-oci")

    full_verification_start = "  full-verification:\n"
    try:
        full_verification_step = workflow_text.split(full_verification_start, 1)[1]
    except IndexError:
        raise SystemExit("CI workflow is missing the full-verification job") from None
    install_dist_marker = "      - name: Build JVM install distributions\n        run: ./gradlew installDist --no-daemon"
    full_verification_marker = "      - name: Run full verification\n        run: make full-verification"
    if (
        install_dist_marker not in full_verification_step
        or full_verification_step.index(install_dist_marker)
        > full_verification_step.index(full_verification_marker)
    ):
        raise SystemExit(
            "full-verification job must build JVM install distributions before make full-verification"
        )

    if not re.search(r"(?m)^\s*-\s+uses:\s+actions/setup-node@v[0-9]+\s*$", workflow_text):
        raise SystemExit("CI contract gate is missing Node setup for OpenSpec")
    if not re.search(
        r"npm install --global --no-fund --no-audit @fission-ai/openspec@1\.15\.0",
        workflow_text,
    ):
        raise SystemExit("CI contract gate is missing pinned OpenSpec installation")
    if "GRADLE_OPTS" not in workflow_text or "Dorg.gradle.parallel=false" not in workflow_text:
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
    if "portal_tools.delivery.native_container" not in workflow_text:
        raise SystemExit("native CI matrix is missing bounded container startup verification")
    if (
        'HEALTHCHECK --interval=5s --timeout=3s --retries=6 CMD ["/app/service", "--healthcheck"]'
        not in native_dockerfile_text
    ):
        raise SystemExit(
            "native OCI Dockerfile must use a portable bounded liveness healthcheck"
        )
    if "portal_tools.delivery.native_artifact" not in workflow_text:
        raise SystemExit(
            "native CI matrix is missing architecture-specific executable verification"
        )
    if "nativeCompile/${{ matrix.service }}" not in workflow_text:
        raise SystemExit(
            "native CI matrix is missing architecture-specific executable verification"
        )
    if 'mkdir -p "native-staging/${{ matrix.service }}"' not in workflow_text:
        raise SystemExit(
            "native CI matrix must stage verified executables outside ignored build paths"
        )
    if '"native-staging/${{ matrix.service }}/${{ matrix.service }}"' not in workflow_text:
        raise SystemExit(
            "native CI matrix must stage verified executables outside ignored build paths"
        )
    if "NATIVE_BINARY" not in workflow_text or "native-staging" not in workflow_text:
        raise SystemExit("native OCI build must receive the staged executable path")
    if 'rm -rf "native-staging/${{ matrix.service }}"' not in workflow_text:
        raise SystemExit("native CI matrix must always remove temporary executable staging")
    if (
        "sha256sum" not in workflow_text
        or "native-checksum-${{ matrix.service }}-${{ matrix.arch }}.sha256" not in workflow_text
    ):
        raise SystemExit("native CI matrix is missing executable checksum evidence")
    if (
        "ARG NATIVE_BINARY" not in native_dockerfile_text
        or 'COPY --chown=65532:65532 --chmod=0555 "${NATIVE_BINARY}" /app/service'
        not in native_dockerfile_text
    ):
        raise SystemExit("native OCI Dockerfile must copy the CI-provided staged executable")

    # FORCE_JAVASCRIPT_ACTIONS_TO_NODE24 must be in reusable and all caller workflows
    if "FORCE_JAVASCRIPT_ACTIONS_TO_NODE24" not in workflow_text:
        raise SystemExit("_reusable-ci.yml is missing FORCE_JAVASCRIPT_ACTIONS_TO_NODE24")
    for caller in ["ci.yml", "ci-pr.yml", "ci-branch.yml"]:
        caller_text = _require_non_empty(repo_root / ".github/workflows" / caller)
        if "FORCE_JAVASCRIPT_ACTIONS_TO_NODE24" not in caller_text:
            raise SystemExit(f"CI workflow {caller} is missing FORCE_JAVASCRIPT_ACTIONS_TO_NODE24")

    ci_pr_permissions = dig(ci_pr_data, "jobs", "ci", "permissions")
    if not isinstance(ci_pr_permissions, dict) or ci_pr_permissions.get("packages") != "write":
        raise SystemExit(
            "CI Pull Request reusable workflow job must grant packages: write"
        )
    ci_pr_inputs = dig(ci_pr_data, "jobs", "ci", "with")
    if not isinstance(ci_pr_inputs, dict) or ci_pr_inputs.get("publish_ghcr") is not False:
        raise SystemExit("CI Pull Request must keep publish_ghcr=false")
    if ci_pr_inputs.get("enable_attestations") != (
        "${{ github.event.pull_request.head.repo.fork == false }}"
    ):
        raise SystemExit("CI Pull Request must disable attestations for fork heads")

    # Verify native matrix has all 11 APP_SERVICES
    native_services_raw = dig(
        workflow_data, "jobs", "native-distroless-oci", "strategy", "matrix", "service"
    )
    if not isinstance(native_services_raw, list) or not native_services_raw:
        raise SystemExit("native-distroless-oci matrix is missing")
    native_services = {str(svc) for svc in native_services_raw}
    missing_native = sorted(EXPECTED_SERVICES - native_services)
    if missing_native:
        raise SystemExit(
            f"CI native-distroless-oci matrix is missing services: {', '.join(missing_native)}"
        )

    # All 11 APP_SERVICES must appear in the reusable workflow text
    for svc in APP_SERVICES:
        if svc not in workflow_text:
            raise SystemExit(f"CI workflow is missing service {svc!r}")

    compose_services_raw = compose_data.get("services") if isinstance(compose_data, dict) else None
    compose_services = (
        set(compose_services_raw.keys()) if isinstance(compose_services_raw, dict) else set()
    )
    missing_compose = sorted(EXPECTED_SERVICES - compose_services)
    if missing_compose:
        raise SystemExit(
            f"Compose is missing services expected by CI: {', '.join(missing_compose)}"
        )

    buildable_services = {
        str(name)
        for name, definition in compose_services_raw.items()
        if isinstance(definition, dict) and "build" in definition
    } if isinstance(compose_services_raw, dict) else set()
    jvm_arrays = _parse_shell_arrays(jvm_build_step)
    if set(jvm_arrays) != {"APP_SERVICES", "MIGRATION_SERVICES", "INFRA_SERVICES"}:
        raise SystemExit("JVM OCI workflow is missing one or more service arrays")
    jvm_build_services = set().union(*jvm_arrays.values())
    missing_jvm_builds = sorted(buildable_services - jvm_build_services)
    unexpected_jvm_builds = sorted(jvm_build_services - buildable_services)
    if missing_jvm_builds or unexpected_jvm_builds:
        details = []
        if missing_jvm_builds:
            details.append("missing: " + ", ".join(missing_jvm_builds))
        if unexpected_jvm_builds:
            details.append("unexpected: " + ", ".join(unexpected_jvm_builds))
        raise SystemExit("JVM OCI build set differs from Compose buildable services (" + "; ".join(details) + ")")

    # Distroless Dockerfile invariants
    infra_docker_dir = repo_root / "infra/docker"
    for dockerfile_path in sorted(infra_docker_dir.iterdir()):
        if not dockerfile_path.name.endswith("Dockerfile"):
            continue
        dockerfile_text = dockerfile_path.read_text(encoding="utf-8")
        if "gcr.io/distroless" in dockerfile_text:
            if not re.search(r"@sha256:[a-f0-9]{64}", dockerfile_text):
                raise SystemExit(
                    f"{dockerfile_path}: Distroless image must be pinned with @sha256:<digest>"
                )
            if "USER 65532:65532" not in dockerfile_text:
                raise SystemExit(
                    f"{dockerfile_path}: Distroless image must set USER 65532:65532"
                )
            if "10001:10001" in dockerfile_text:
                raise SystemExit(
                    f"{dockerfile_path}: Distroless image must not use 10001:10001"
                )
            if "/bin/sh" in dockerfile_text or "CMD-SHELL" in dockerfile_text:
                raise SystemExit(
                    f"{dockerfile_path}: Distroless image must not use /bin/sh or CMD-SHELL"
                )
            if not re.search(r"ENTRYPOINT\s+\[", dockerfile_text):
                raise SystemExit(
                    f"{dockerfile_path}: Distroless image must use exec-form ENTRYPOINT"
                )

    print(
        f"CI delivery matrix passed: {len(EXPECTED_SERVICES)} services in native matrix, "
        "JVM builds via reusable workflow"
    )


def main(argv: list[str] | None = None) -> int:
    _ = argv
    run(default_repo_root())
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
