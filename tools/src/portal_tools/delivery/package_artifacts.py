"""Build JVM artifacts and emit/verify SHA-256 checksums and CycloneDX BOM evidence."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import signal
import subprocess
import tempfile
import threading
import time
from collections.abc import Iterator, Sequence
from contextlib import contextmanager
from pathlib import Path
from typing import Any

from portal_tools.checks._common import default_repo_root, load_json_strict
from portal_tools.delivery._common import fail

SHA256_RE = re.compile(r"^[a-f0-9]{64}$")

RUNTIME_ARTIFACT_INIT_SCRIPT = """\
gradle.projectsEvaluated {
    rootProject.subprojects.findAll { it.name.endsWith('-service') }.each { service ->
        service.tasks.register('runtimeArtifactEvidence') {
            doLast {
                def components = service.configurations.getByName('runtimeClasspath').resolvedConfiguration.resolvedArtifacts.collect { artifact ->
                    def id = artifact.moduleVersion.id
                    [type: 'library', group: id.group, name: id.name,
                        version: id.version, purl: "pkg:maven/${id.group}/${id.name}@${id.version}",
                        hashes: [[alg: 'SHA-256', content: java.security.MessageDigest.getInstance('SHA-256').digest(artifact.file.bytes).encodeHex().toString()]]]
                }
                new File(service.layout.buildDirectory.get().asFile, 'runtime-artifacts.json').text =
                    groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(components)) + '\\n'
            }
        }
    }
}
"""


@contextmanager
def gradle_output_lock(lock_dir: Path) -> Iterator[None]:
    """Acquire the repository's atomic directory lock for Gradle output."""
    lock_dir.parent.mkdir(parents=True, exist_ok=True)
    is_main = threading.current_thread() is threading.main_thread()

    def _handle_signal(signum: int, _frame: Any) -> None:
        raise SystemExit(128 + signum)

    prev_sigint = signal.getsignal(signal.SIGINT) if is_main else None
    prev_sigterm = signal.getsignal(signal.SIGTERM) if is_main else None
    if is_main:
        signal.signal(signal.SIGINT, _handle_signal)
        signal.signal(signal.SIGTERM, _handle_signal)

    acquired = False
    try:
        while True:
            try:
                os.mkdir(lock_dir)
                acquired = True
                break
            except FileExistsError:
                time.sleep(1)
        yield
    finally:
        if acquired:
            try:
                os.rmdir(lock_dir)
            except OSError:
                pass
        if is_main:
            signal.signal(signal.SIGINT, prev_sigint)
            signal.signal(signal.SIGTERM, prev_sigterm)


def sha256_file(path: Path) -> str:
    """Return the lowercase hex SHA-256 digest of a file."""
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(65536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def find_service_jars(services_dir: Path) -> list[Path]:
    """Find packaged executable service JARs under services/*-service/build/libs."""
    if not services_dir.is_dir():
        return []
    jars: list[Path] = []
    for service_dir in sorted(services_dir.iterdir()):
        if not service_dir.is_dir() or not service_dir.name.endswith("-service"):
            continue
        libs_dir = service_dir / "build" / "libs"
        if not libs_dir.is_dir():
            continue
        for candidate in sorted(libs_dir.iterdir()):
            if (
                candidate.is_file()
                and candidate.suffix == ".jar"
                and not candidate.name.endswith(("-plain.jar", "-sources.jar", "-javadoc.jar"))
            ):
                jars.append(candidate)
    return jars


def build_cyclonedx_bom(services_dir: Path, artifacts: Sequence[Path]) -> dict[str, Any]:
    """Assemble a CycloneDX 1.5 BOM from packaged JARs and resolved runtime dependencies."""
    deduped_deps: dict[str, dict[str, Any]] = {}
    if services_dir.is_dir():
        for service_dir in sorted(services_dir.iterdir()):
            if not service_dir.is_dir() or not service_dir.name.endswith("-service"):
                continue
            runtime_file = service_dir / "build" / "runtime-artifacts.json"
            if not runtime_file.is_file():
                continue
            entries = load_json_strict(runtime_file)
            if not isinstance(entries, list):
                fail(f"invalid runtime-artifacts.json in {service_dir.name}")
            for component in entries:
                if isinstance(component, dict) and component.get("purl"):
                    deduped_deps[str(component["purl"])] = component

    dependencies = list(deduped_deps.values())
    if not dependencies or any(
        not isinstance(comp.get("hashes"), list)
        or not comp["hashes"]
        or not isinstance(comp["hashes"][0], dict)
        or not comp["hashes"][0].get("content")
        for comp in dependencies
    ):
        fail("resolved dependency evidence is missing")

    components: list[dict[str, Any]] = [
        {
            "type": "application",
            "name": artifact.name,
            "version": "0.1.0-SNAPSHOT",
            "hashes": [{"alg": "SHA-256", "content": sha256_file(artifact)}],
        }
        for artifact in artifacts
    ]
    components.extend(dependencies)

    return {
        "bomFormat": "CycloneDX",
        "specVersion": "1.5",
        "version": 1,
        "components": components,
    }


def _run_gradlew(repo_root: Path, args: Sequence[str]) -> None:
    gradlew = repo_root / "gradlew"
    if not gradlew.is_file():
        fail(f"Gradle wrapper not found: {gradlew}")
    result = subprocess.run([str(gradlew), *args], cwd=repo_root, check=False)
    if result.returncode != 0:
        fail(f"gradlew {' '.join(args)} failed with exit code {result.returncode}")


def package_artifacts(repo_root: Path | None = None) -> Path:
    """Build service JARs and emit checksums.sha256 and CycloneDX bom.json."""
    root = repo_root or default_repo_root()
    lock_env = os.environ.get("GRADLE_OUTPUT_LOCK")
    lock_dir = Path(lock_env) if lock_env else root / ".gradle-output.lock"
    evidence_dir = root / "build" / "package-evidence"
    checksums_path = evidence_dir / "checksums.sha256"
    bom_path = evidence_dir / "bom.json"

    with gradle_output_lock(lock_dir):
        evidence_dir.mkdir(parents=True, exist_ok=True)
        checksums_path.unlink(missing_ok=True)
        bom_path.unlink(missing_ok=True)

        _run_gradlew(root, ["assemble", "--no-daemon"])

        artifacts = find_service_jars(root / "services")
        if not artifacts:
            fail("no packaged service jars found")

        checksum_lines = [f"{sha256_file(artifact)}  {artifact}\n" for artifact in artifacts]
        checksums_path.write_text("".join(checksum_lines), encoding="utf-8")

        with tempfile.NamedTemporaryFile(
            mode="w", suffix=".gradle", encoding="utf-8", delete=False
        ) as tmp_init:
            tmp_init.write(RUNTIME_ARTIFACT_INIT_SCRIPT)
            init_path = Path(tmp_init.name)
        try:
            _run_gradlew(root, ["-I", str(init_path), "runtimeArtifactEvidence", "--no-daemon"])
        finally:
            init_path.unlink(missing_ok=True)

        bom = build_cyclonedx_bom(root / "services", artifacts)
        bom_path.write_text(json.dumps(bom, indent=2) + "\n", encoding="utf-8")

    print(f"packaging evidence written to {evidence_dir}")
    return evidence_dir


def verify_package_smoke(evidence_dir: Path | None = None, *, repo_root: Path | None = None) -> None:
    """Verify checksums.sha256 and CycloneDX bom.json exist and pass schema/hash checks."""
    resolved_dir = evidence_dir or ((repo_root or default_repo_root()) / "build" / "package-evidence")
    checksums_path = resolved_dir / "checksums.sha256"
    bom_path = resolved_dir / "bom.json"

    if not checksums_path.is_file() or checksums_path.stat().st_size == 0:
        fail(f"missing or empty checksum file: {checksums_path}")

    checksum_lines = [
        line for line in checksums_path.read_text(encoding="utf-8").splitlines() if line.strip()
    ]
    if not checksum_lines:
        fail(f"empty checksum file: {checksums_path}")
    for line in checksum_lines:
        parts = line.split()
        if len(parts) < 2 or not SHA256_RE.match(parts[0]):
            fail(f"invalid SHA-256 entry in {checksums_path}: {line}")

    if not bom_path.is_file() or bom_path.stat().st_size == 0:
        fail(f"missing or empty BOM file: {bom_path}")

    bom = load_json_strict(bom_path)
    if not isinstance(bom, dict) or bom.get("bomFormat") != "CycloneDX":
        fail(f"invalid CycloneDX bomFormat in {bom_path}")

    components = bom.get("components")
    if not isinstance(components, list):
        fail(f"invalid components list in {bom_path}")

    has_valid_library = False
    for component in components:
        if not isinstance(component, dict):
            fail(f"invalid component entry in {bom_path}")
        hashes = component.get("hashes")
        if not isinstance(hashes, list) or not hashes:
            fail(f"component has missing, empty, or invalid hashes in {bom_path}")

        has_valid_sha256 = False
        for h in hashes:
            if not isinstance(h, dict):
                fail(f"invalid hash object in {bom_path}")
            if h.get("alg") == "SHA-256":
                if not SHA256_RE.match(str(h.get("content", ""))):
                    fail(f"invalid SHA-256 hash in {bom_path}: {h.get('content')!r}")
                has_valid_sha256 = True

        if not has_valid_sha256:
            fail(f"component missing valid SHA-256 hash in {bom_path}")

        if component.get("type") == "library" and component.get("purl"):
            has_valid_library = True

    if not has_valid_library:
        fail(f"BOM missing library component with purl and valid SHA-256 hash: {bom_path}")

    print("package smoke passed")


def main(argv: Sequence[str] | None = None) -> int:
    """Run packaging or smoke verification."""
    parser = argparse.ArgumentParser(description="Package JVM artifacts and verify BOM evidence.")
    parser.add_argument(
        "--smoke",
        action="store_true",
        help="Verify existing package-evidence checksums and CycloneDX BOM.",
    )
    parser.add_argument("--evidence-dir", type=Path, default=None, help="Evidence directory override.")
    parser.add_argument("--repo-root", type=Path, default=None, help="Repository root override.")
    args = parser.parse_args(argv)

    if args.smoke:
        verify_package_smoke(evidence_dir=args.evidence_dir, repo_root=args.repo_root)
    else:
        package_artifacts(repo_root=args.repo_root)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
