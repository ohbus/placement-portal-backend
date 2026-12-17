import json
import shutil
import subprocess
import sys
from itertools import product
from pathlib import Path

import pytest
import yaml

WORKFLOWS = Path(__file__).resolve().parents[2] / ".github/workflows"
NATIVE = yaml.safe_load((WORKFLOWS / "_reusable-ci.yml").read_text())["jobs"][
    "native-distroless-oci"
]
BRANCH = yaml.safe_load((WORKFLOWS / "ci-branch.yml").read_text())["jobs"]
MATRIX = NATIVE["strategy"]["matrix"]
DIGEST = "sha256:" + "a" * 64


@pytest.fixture
def run_step(tmp_path):
    # Only expose local utilities to the workflow, never a real registry client.
    for tool in ("sed", "tail", "find"):
        (tmp_path / tool).symlink_to(shutil.which(tool))
    (tmp_path / "python3").symlink_to(sys.executable)

    def run(job, name, **matrix):
        script = next(step["run"] for step in job["steps"] if step.get("name") == name)
        for key, value in matrix.items():
            script = script.replace("${{ matrix." + key + " }}", value)
        return subprocess.run(
            ["/bin/bash", "-eo", "pipefail", "-c", script],
            cwd=tmp_path,
            check=False,
            env={"PATH": tmp_path, "GITHUB_WORKSPACE": tmp_path, "GITHUB_OUTPUT": tmp_path / "out"},
            capture_output=True,
            text=True,
        )

    return run


@pytest.mark.parametrize("digest", [DIGEST, DIGEST + "f"])
def test_tag_prefixed_push(tmp_path, run_step, digest):
    archives = tmp_path / "native-archives"
    archives.mkdir()
    docker = tmp_path / "docker"
    docker.write_text(
        f'#!/bin/bash\n[[ $1 == push ]] || exit 1\necho "amd64: digest: {digest} size: 123"\n'
    )
    docker.chmod(0o755)
    result = run_step(
        NATIVE, "Push per-arch digest to GHCR", service="gateway-service", arch="amd64"
    )
    payload = archives / "gateway-service-amd64-digest.json"
    if digest == DIGEST:
        assert result.returncode == 0, result.stderr
        assert json.loads(payload.read_text()) == {
            "service": "gateway-service",
            "arch": "amd64",
            "digest": DIGEST,
        }
    else:
        assert result.returncode != 0
        assert not payload.exists()


@pytest.mark.parametrize(
    "push_output",
    [
        "denied: requested access to the resource is denied",
        f"amd64: digest: {DIGEST} size: 123\namd64: digest: {DIGEST} size: 123",
        "amd64: digest: sha256:not-a-digest size: 123",
        f"amd64: digest: {DIGEST} size: 123\namd64: digest: sha256:not-a-digest size: 123",
    ],
    ids=["failed-push", "duplicate-digest", "malformed-digest", "mixed-output"],
)
def test_invalid_push_output_is_rejected(tmp_path, run_step, push_output):
    archives = tmp_path / "native-archives"
    archives.mkdir()
    docker = tmp_path / "docker"
    lines = "\n".join(f"printf '%s\\n' {line!r}" for line in push_output.splitlines())
    docker.write_text(f"#!/bin/bash\n[[ $1 == push ]] || exit 1\n{lines}\n")
    docker.chmod(0o755)

    result = run_step(
        NATIVE, "Push per-arch digest to GHCR", service="gateway-service", arch="amd64"
    )

    assert result.returncode != 0
    assert not (archives / "gateway-service-amd64-digest.json").exists()


def test_verify_all_payload_identities(tmp_path, run_step):
    directory = tmp_path / "ghcr-digests"
    directory.mkdir()
    for service, arch in product(MATRIX["service"], MATRIX["arch"]):
        payload = directory / f"{service}-{arch}-digest.json"
        payload.write_text(json.dumps({"service": service, "arch": arch, "digest": DIGEST}))
    assert len(list(directory.iterdir())) == 22
    job = BRANCH["publish-native-multiarch"]
    step = "Verify all 22 per-arch digest payloads"
    result = run_step(job, step)
    assert result.returncode == 0, result.stdout + result.stderr
    (directory / "gateway-service-amd64-digest.json").write_bytes(
        (directory / "gateway-service-arm64-digest.json").read_bytes()
    )
    result = run_step(job, step)
    assert result.returncode != 0
    assert "payload identity mismatch" in result.stderr


def test_saved_digest_requires_service_sbom(tmp_path, run_step):
    service = "finance-service"
    manifest = tmp_path / "ghcr-native-digests/ghcr-native-digests.json"
    manifest.parent.mkdir()
    digests = {svc: f"sha256:{i:064x}" for i, svc in enumerate(MATRIX["service"])}
    manifest.write_text(json.dumps(digests))
    root = tmp_path / "gradle-build-artifacts/services"
    for svc in ("gateway-service", service):
        sbom = root / svc / "build/reports/cyclonedx/bom.json"
        sbom.parent.mkdir(parents=True)
        sbom.write_text(json.dumps({"bomFormat": "CycloneDX", "components": [{"name": svc}]}))
    job = BRANCH["attest-native-multiarch"]
    step = "Resolve saved multi-arch index digest and service SBOM"
    output = tmp_path / "out"
    result = run_step(job, step, service=service)
    assert result.returncode == 0, result.stdout + result.stderr
    assert output.read_text().splitlines() == [f"digest={digests[service]}", f"sbom_path={sbom}"]
    output.unlink()
    sbom.unlink()
    result = run_step(job, step, service=service)
    assert result.returncode != 0
    assert not output.exists()
