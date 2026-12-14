"""Unit and negative tests for portal_tools.delivery."""

from __future__ import annotations

import json
import os
import signal
import stat
import struct
import subprocess
import sys
from pathlib import Path
from typing import Any

import pytest

from portal_tools.checks._common import default_repo_root, load_yaml_strict
from portal_tools.delivery import (
    compose_config,
    docker_package,
    docker_runtime,
    migration_boundaries,
    native_artifact,
    native_capability,
    oci_artifact,
    package_artifacts,
)
from portal_tools.delivery._common import APP_SERVICES

REPO_ROOT = default_repo_root()
VALID_SHA256 = "a" * 64


def _minimal_valid_compose_payload() -> dict[str, Any]:
    services: dict[str, Any] = {}
    for svc in compose_config.LONG_RUNNING_SERVICES:
        services[svc] = {
            "healthcheck": {"test": ["CMD", "true"]},
            "tmpfs": ["/tmp"],
            "depends_on": {"postgres": {"condition": "service_healthy"}}
            if svc != "postgres"
            else {},
        }
    for mig in compose_config.MIGRATION_SERVICES:
        services[mig] = {
            "restart": "no",
            "depends_on": {"postgres": {"condition": "service_healthy"}},
        }
    return {"services": services}


def _make_elf64_exec(*, machine: int, e_type: int = 2, with_interp: bool = False) -> bytes:
    """Build a minimal 64-bit little-endian ELF header (optionally with PT_INTERP)."""
    e_ident = b"\x7fELF" + bytes([2, 1, 1, 0]) + b"\x00" * 8
    e_phoff = 64 if with_interp else 0
    e_phentsize = 56 if with_interp else 0
    e_phnum = 1 if with_interp else 0
    header = e_ident + struct.pack(
        "<HHIQQQIHHHHHH",
        e_type,
        machine,
        1,  # e_version
        0,  # e_entry
        e_phoff,
        0,  # e_shoff
        0,  # e_flags
        64,  # e_ehsize
        e_phentsize,
        e_phnum,
        0,
        0,
        0,
    )
    if with_interp:
        phdr = struct.pack("<IIQQQQQQ", 3, 4, 0, 0, 0, 0, 0, 0)  # PT_INTERP = 3
        return header + phdr
    return header


def _make_macho64(*, cputype: int, filetype: int = 2) -> bytes:
    """Build a minimal 64-bit little-endian Mach-O header."""
    return b"\xcf\xfa\xed\xfe" + struct.pack("<IIIIIII", cputype, 0, filetype, 0, 0, 0, 0)


def _make_fat_macho(slices: list[tuple[int, bytes]]) -> bytes:
    """Build a minimal big-endian universal (0xCAFEBABE) Mach-O binary."""
    header_size = 8 + len(slices) * 20
    offset = header_size
    arch_entries: list[bytes] = []
    payloads: list[bytes] = []
    for cputype, slice_bytes in slices:
        arch_entries.append(struct.pack(">IIIII", cputype, 0, offset, len(slice_bytes), 0))
        payloads.append(slice_bytes)
        offset += len(slice_bytes)
    return (
        b"\xca\xfe\xba\xbe"
        + struct.pack(">I", len(slices))
        + b"".join(arch_entries)
        + b"".join(payloads)
    )


def _write_executable(path: Path, data: bytes) -> None:
    path.write_bytes(data)
    path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)


# ---------------------------------------------------------------------------
# compose_config tests
# ---------------------------------------------------------------------------


def test_compose_config_passes_on_repo_compose_yaml() -> None:
    """Verify compose_config passes when invoked via python -m against repo compose.yaml."""
    result = subprocess.run(
        [sys.executable, "-m", "portal_tools.delivery.compose_config"],
        cwd=REPO_ROOT,
        capture_output=True,
        text=True,
        check=False,
    )
    assert result.returncode == 0, f"stdout:\n{result.stdout}\nstderr:\n{result.stderr}"
    assert "compose configuration passed" in result.stdout


def test_postgres_major_upgrade_uses_a_versioned_persistent_volume() -> None:
    """Keep PostgreSQL 19 from opening the unversioned PostgreSQL 18 volume."""
    compose = load_yaml_strict(REPO_ROOT / "infra/compose/docker-compose.yml")
    postgres_volumes = compose["services"]["postgres"]["volumes"]

    assert "postgres-data-v19:/var/lib/postgresql" in postgres_volumes
    assert "postgres-data-v19" in compose["volumes"]
    assert "postgres-data:/var/lib/postgresql" not in postgres_volumes


def test_compose_config_rejects_missing_healthcheck() -> None:
    """Reject a long-running service without a healthcheck."""
    payload = _minimal_valid_compose_payload()
    del payload["services"]["gateway-service"]["healthcheck"]
    errors = compose_config.validate_compose_config(payload)
    assert "missing healthcheck: gateway-service" in errors


def test_compose_config_rejects_implicit_service_started() -> None:
    """Reject depends_on entries without an explicit non-service_started condition."""
    payload = _minimal_valid_compose_payload()
    payload["services"]["gateway-service"]["depends_on"]["kafka"] = {}
    errors = compose_config.validate_compose_config(payload)
    assert "implicit service_started dependency: gateway-service -> kafka" in errors


def test_compose_config_rejects_invalid_tmpfs() -> None:
    """Reject relative tmpfs mounts not starting with '/'."""
    payload = _minimal_valid_compose_payload()
    payload["services"]["gateway-service"]["tmpfs"] = ["relative/tmp"]
    errors = compose_config.validate_compose_config(payload)
    assert "invalid tmpfs mount: gateway-service -> relative/tmp" in errors


# ---------------------------------------------------------------------------
# package_artifacts BOM / checksum tests
# ---------------------------------------------------------------------------


def _write_valid_package_evidence(evidence_dir: Path) -> None:
    evidence_dir.mkdir(parents=True, exist_ok=True)
    (evidence_dir / "checksums.sha256").write_text(
        f"{VALID_SHA256}  services/gateway-service/build/libs/gateway-service.jar\n",
        encoding="utf-8",
    )
    bom = {
        "bomFormat": "CycloneDX",
        "specVersion": "1.5",
        "version": 1,
        "components": [
            {
                "type": "application",
                "name": "gateway-service.jar",
                "version": "0.1.0-SNAPSHOT",
                "hashes": [{"alg": "SHA-256", "content": VALID_SHA256}],
            },
            {
                "type": "library",
                "group": "io.micronaut",
                "name": "micronaut-core",
                "version": "4.0.0",
                "purl": "pkg:maven/io.micronaut/micronaut-core@4.0.0",
                "hashes": [{"alg": "SHA-256", "content": VALID_SHA256}],
            },
        ],
    }
    (evidence_dir / "bom.json").write_text(json.dumps(bom), encoding="utf-8")


def test_package_smoke_passes_on_valid_synthetic_bom(tmp_path: Path) -> None:
    """Valid synthetic checksums.sha256 and CycloneDX bom.json pass --smoke."""
    evidence_dir = tmp_path / "package-evidence"
    _write_valid_package_evidence(evidence_dir)
    rc = package_artifacts.main(["--smoke", "--evidence-dir", str(evidence_dir)])
    assert rc == 0


def test_package_smoke_fails_on_missing_checksum_file(tmp_path: Path) -> None:
    """Missing checksums.sha256 fails closed."""
    evidence_dir = tmp_path / "package-evidence"
    _write_valid_package_evidence(evidence_dir)
    (evidence_dir / "checksums.sha256").unlink()
    with pytest.raises(SystemExit) as exc:
        package_artifacts.verify_package_smoke(evidence_dir=evidence_dir)
    assert exc.value.code != 0


def test_package_smoke_fails_on_invalid_sha256_in_bom(tmp_path: Path) -> None:
    """Invalid SHA-256 hash content in bom.json fails closed."""
    evidence_dir = tmp_path / "package-evidence"
    _write_valid_package_evidence(evidence_dir)
    bom_path = evidence_dir / "bom.json"
    bom = json.loads(bom_path.read_text(encoding="utf-8"))
    bom["components"][1]["hashes"][0]["content"] = "not-a-valid-sha256"
    bom_path.write_text(json.dumps(bom), encoding="utf-8")
    with pytest.raises(SystemExit) as exc:
        package_artifacts.verify_package_smoke(evidence_dir=evidence_dir)
    assert exc.value.code != 0


def test_package_smoke_fails_on_missing_sha256_in_bom(tmp_path: Path) -> None:
    """Missing hashes on library or application component in bom.json fails closed."""
    evidence_dir = tmp_path / "package-evidence"
    _write_valid_package_evidence(evidence_dir)
    bom_path = evidence_dir / "bom.json"
    bom = json.loads(bom_path.read_text(encoding="utf-8"))
    del bom["components"][1]["hashes"]
    bom_path.write_text(json.dumps(bom), encoding="utf-8")
    with pytest.raises(SystemExit) as exc:
        package_artifacts.verify_package_smoke(evidence_dir=evidence_dir)
    assert exc.value.code != 0

    _write_valid_package_evidence(evidence_dir)
    bom = json.loads(bom_path.read_text(encoding="utf-8"))
    del bom["components"][0]["hashes"]
    bom_path.write_text(json.dumps(bom), encoding="utf-8")
    with pytest.raises(SystemExit) as exc2:
        package_artifacts.verify_package_smoke(evidence_dir=evidence_dir)
    assert exc2.value.code != 0


def test_package_smoke_fails_on_filenameless_checksum_line(tmp_path: Path) -> None:
    """Checksum line without a filename fails closed."""
    evidence_dir = tmp_path / "package-evidence"
    _write_valid_package_evidence(evidence_dir)
    (evidence_dir / "checksums.sha256").write_text(f"{VALID_SHA256}\n", encoding="utf-8")
    with pytest.raises(SystemExit) as exc:
        package_artifacts.verify_package_smoke(evidence_dir=evidence_dir)
    assert exc.value.code != 0


def test_gradle_output_lock_releases_on_exception(tmp_path: Path) -> None:
    """gradle_output_lock removes the lock directory when the body raises."""
    lock_dir = tmp_path / ".gradle-output.lock"
    with pytest.raises(RuntimeError, match="boom"), package_artifacts.gradle_output_lock(lock_dir):
        assert lock_dir.is_dir()
        raise RuntimeError("boom")
    assert not lock_dir.exists()


@pytest.mark.parametrize("sig", [signal.SIGINT, signal.SIGTERM])
def test_gradle_output_lock_releases_on_signal(tmp_path: Path, sig: signal.Signals) -> None:
    """gradle_output_lock removes the lock directory on SIGINT and SIGTERM."""
    lock_dir = tmp_path / ".gradle-output.lock"
    with pytest.raises(SystemExit) as exc, package_artifacts.gradle_output_lock(lock_dir):
        assert lock_dir.is_dir()
        os.kill(os.getpid(), sig)
    assert exc.value.code == 128 + sig
    assert not lock_dir.exists()


# ---------------------------------------------------------------------------
# oci_artifact tests
# ---------------------------------------------------------------------------


def test_oci_artifact_validate_config_passes_for_service_and_migration() -> None:
    """Valid service and migration OCI Config payloads pass."""
    oci_artifact.validate_oci_config(
        "ci-oci-gateway-service",
        "gateway-service",
        {
            "User": "65532:65532",
            "Env": ["JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=75.0"],
            "Entrypoint": ["/opt/java/bin/java", "@/app/main-class"],
            "Healthcheck": {"Test": ["CMD", "/opt/java/bin/java", "-cp", "/app/lib/*",
                                     "com.subhrodip.placementportal.health.Healthcheck"]},
        },
    )
    oci_artifact.validate_oci_config(
        "ci-oci-finance-migration",
        "finance-migration",
        {
            "User": "65532:65532",
            "Env": ["JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=75.0"],
            "Entrypoint": ["/opt/java/bin/java", "-cp", "/app/migration-lib/*:/app/lib/*",
                           "com.subhrodip.placementportal.migration.MigrationRunner"],
        },
    )


@pytest.mark.parametrize(
    "mutator",
    [
        lambda c: c.update({"User": "0:0"}),
        lambda c: c.update({"User": "10001:10001"}),
        lambda c: c.update({"Env": ["PATH=/usr/bin"]}),
        lambda c: c.update({"Entrypoint": ["/bin/sh", "-c", "sleep 1"]}),
        lambda c: c.update({"Healthcheck": {"Test": ["CMD-SHELL", "curl -f http://localhost:8080/health"]}}),
        lambda c: c.update({"Healthcheck": {"Test": ["NONE"]}}),
    ],
)
def test_oci_artifact_validate_config_fails_closed(mutator: Any) -> None:
    """Invalid user, env, entrypoint, or healthcheck fails closed."""
    config: dict[str, Any] = {
        "User": "65532:65532",
        "Env": ["JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=75.0"],
        "Entrypoint": ["/opt/java/bin/java", "@/app/main-class"],
        "Healthcheck": {"Test": ["CMD", "/opt/java/bin/java", "-cp", "/app/lib/*",
                                 "com.subhrodip.placementportal.health.Healthcheck"]},
    }
    mutator(config)
    with pytest.raises(SystemExit) as exc:
        oci_artifact.validate_oci_config("ci-oci-gateway-service", "gateway-service", config)
    assert exc.value.code != 0


# ---------------------------------------------------------------------------
# native_artifact tests
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("header", "arch"),
    [
        (_make_elf64_exec(machine=0x3E), "amd64"),
        (_make_elf64_exec(machine=0xB7, e_type=3, with_interp=True), "arm64"),
        (_make_macho64(cputype=0x01000007), "amd64"),
        (_make_macho64(cputype=0x0100000C), "arm64"),
    ],
)
def test_native_artifact_passes_for_valid_elf_and_macho(
    tmp_path: Path, header: bytes, arch: str
) -> None:
    """Valid ELF and Mach-O executables pass for matching architecture."""
    binary = tmp_path / "gateway-service"
    _write_executable(binary, header)
    native_artifact.verify_native_artifact("gateway-service", binary, arch)


def test_native_artifact_fails_on_arch_mismatch(tmp_path: Path) -> None:
    """ELF or Mach-O architecture mismatch fails closed."""
    elf_amd64 = tmp_path / "elf-amd64"
    _write_executable(elf_amd64, _make_elf64_exec(machine=0x3E))
    with pytest.raises(SystemExit) as exc:
        native_artifact.verify_native_artifact("gateway-service", elf_amd64, "arm64")
    assert exc.value.code == 1

    macho_arm64 = tmp_path / "macho-arm64"
    _write_executable(macho_arm64, _make_macho64(cputype=0x0100000C))
    with pytest.raises(SystemExit) as exc2:
        native_artifact.verify_native_artifact("gateway-service", macho_arm64, "amd64")
    assert exc2.value.code == 1


def test_native_artifact_rejects_shared_library_and_non_binary(tmp_path: Path) -> None:
    """Shared libraries (ET_DYN without PT_INTERP, MH_DYLIB) and scripts fail closed."""
    elf_so = tmp_path / "libfoo.so"
    _write_executable(elf_so, _make_elf64_exec(machine=0x3E, e_type=3, with_interp=False))
    with pytest.raises(SystemExit) as exc:
        native_artifact.verify_native_artifact("gateway-service", elf_so, "amd64")
    assert exc.value.code == 1

    macho_dylib = tmp_path / "libfoo.dylib"
    _write_executable(macho_dylib, _make_macho64(cputype=0x0100000C, filetype=6))
    with pytest.raises(SystemExit) as exc2:
        native_artifact.verify_native_artifact("gateway-service", macho_dylib, "arm64")
    assert exc2.value.code == 1

    script = tmp_path / "not-native"
    _write_executable(script, b"#!/bin/sh\necho hi\n")
    with pytest.raises(SystemExit) as exc3:
        native_artifact.verify_native_artifact("gateway-service", script, "amd64")
    assert exc3.value.code == 1


def test_native_artifact_rejects_unsupported_arch_with_exit_2(tmp_path: Path) -> None:
    """Unsupported expected architecture exits with code 2."""
    binary = tmp_path / "gateway-service"
    _write_executable(binary, _make_elf64_exec(machine=0x3E))
    with pytest.raises(SystemExit) as exc:
        native_artifact.verify_native_artifact("gateway-service", binary, "riscv64")
    assert exc.value.code == 2


def test_native_artifact_fat_macho_valid_and_invalid(tmp_path: Path) -> None:
    """Universal 0xCAFEBABE Mach-O passes when all slices are executable, else fails closed."""
    valid_fat = tmp_path / "gateway-service-fat"
    _write_executable(
        valid_fat,
        _make_fat_macho(
            [
                (0x01000007, _make_macho64(cputype=0x01000007, filetype=2)),
                (0x0100000C, _make_macho64(cputype=0x0100000C, filetype=2)),
            ]
        ),
    )
    native_artifact.verify_native_artifact("gateway-service", valid_fat, "amd64")
    native_artifact.verify_native_artifact("gateway-service", valid_fat, "arm64")

    non_exec_slice_fat = tmp_path / "gateway-service-bad-slice"
    _write_executable(
        non_exec_slice_fat,
        _make_fat_macho(
            [
                (0x01000007, _make_macho64(cputype=0x01000007, filetype=2)),
                (0x0100000C, _make_macho64(cputype=0x0100000C, filetype=6)),
            ]
        ),
    )
    with pytest.raises(SystemExit) as exc:
        native_artifact.verify_native_artifact("gateway-service", non_exec_slice_fat, "amd64")
    assert exc.value.code == 1

    mixed_arch_fat = tmp_path / "gateway-service-mixed-arch"
    _write_executable(
        mixed_arch_fat,
        _make_fat_macho(
            [
                (0x0100000C, _make_macho64(cputype=0x0100000C, filetype=2)),
                (0xDEADBEEF, _make_macho64(cputype=0xDEADBEEF, filetype=2)),
            ]
        ),
    )
    with pytest.raises(SystemExit) as exc2:
        native_artifact.verify_native_artifact("gateway-service", mixed_arch_fat, "amd64")
    assert exc2.value.code == 1


# ---------------------------------------------------------------------------
# native_capability tests
# ---------------------------------------------------------------------------


PINNED_PLUGIN = 'implementation("org.graalvm.buildtools:native-gradle-plugin:1.1.20")'
OLD_PLUGIN = PINNED_PLUGIN.replace("1.1.20", "0.11.1")


def _setup_native_capability_repo(tmp_path: Path) -> Path:
    build_logic = tmp_path / "build-logic"
    conventions = build_logic / "src" / "main" / "kotlin"
    conventions.mkdir(parents=True)
    (build_logic / "build.gradle.kts").write_text(
        f"/* {OLD_PLUGIN} */\n{PINNED_PLUGIN} // {OLD_PLUGIN}\n",
        encoding="utf-8",
    )
    (conventions / "erp.service-conventions.gradle.kts").write_text(
        'pluginManager.apply("org.graalvm.buildtools.native")\n',
        encoding="utf-8",
    )
    for svc in APP_SERVICES:
        svc_dir = tmp_path / "services" / svc
        svc_dir.mkdir(parents=True)
        (svc_dir / "build.gradle.kts").write_text("plugins { id(\"erp.service-conventions\") }\n")
    return tmp_path


def test_native_capability_passes_when_configured(tmp_path: Path) -> None:
    """Verify native_capability passes with a working native-image binary and conventions."""
    repo = _setup_native_capability_repo(tmp_path)
    fake_bin = tmp_path / "native-image"
    _write_executable(fake_bin, b"#!/bin/sh\necho 'native-image 25'\n")
    native_capability.check_native_capability(repo_root=repo, native_image_bin=str(fake_bin))


@pytest.mark.parametrize(
    "declarations",
    [
        OLD_PLUGIN,
        f"// {PINNED_PLUGIN}\n{OLD_PLUGIN}",
        f"/*\n{PINNED_PLUGIN}\n*/\n{OLD_PLUGIN}",
        f"/* {PINNED_PLUGIN} */",
        f"/* outer /* nested {PINNED_PLUGIN} */ still commented */",
        f'"/* {PINNED_PLUGIN} */"',
        f"{PINNED_PLUGIN}\n{OLD_PLUGIN}",
        f"{PINNED_PLUGIN}\n{PINNED_PLUGIN}",
        f'{PINNED_PLUGIN}\n{PINNED_PLUGIN[:-1]}',
        f"{PINNED_PLUGIN}\n{PINNED_PLUGIN.replace('implementation', 'testImplementation')}",
        PINNED_PLUGIN.replace("implementation", "testImplementation"),
        PINNED_PLUGIN.replace("1.1.20", "1.1.200"),
    ],
)
def test_native_capability_rejects_invalid_plugin(tmp_path: Path, declarations: str) -> None:
    """Only one active pinned implementation dependency is supported."""
    repo = _setup_native_capability_repo(tmp_path)
    (repo / "build-logic" / "build.gradle.kts").write_text(declarations, encoding="utf-8")
    fake_bin = tmp_path / "native-image"
    _write_executable(fake_bin, b"#!/bin/sh\necho 'native-image 25'\n")
    with pytest.raises(SystemExit) as exc:
        native_capability.check_native_capability(repo_root=repo, native_image_bin=str(fake_bin))
    assert exc.value.code == 2


def test_native_capability_exits_2_when_binary_missing(tmp_path: Path, monkeypatch: Any) -> None:
    """Missing native-image executable exits with code 2."""
    repo = _setup_native_capability_repo(tmp_path)
    monkeypatch.setenv("PATH", str(tmp_path / "empty-bin"))
    monkeypatch.delenv("JAVA_HOME", raising=False)
    with pytest.raises(SystemExit) as exc:
        native_capability.check_native_capability(repo_root=repo)
    assert exc.value.code == 2


def test_native_capability_exits_2_when_service_build_missing(tmp_path: Path) -> None:
    """Missing service build.gradle.kts exits with code 2."""
    repo = _setup_native_capability_repo(tmp_path)
    (repo / "services" / "admin-service" / "build.gradle.kts").unlink()
    fake_bin = tmp_path / "native-image"
    _write_executable(fake_bin, b"#!/bin/sh\necho 'native-image 25'\n")
    with pytest.raises(SystemExit) as exc:
        native_capability.check_native_capability(repo_root=repo, native_image_bin=str(fake_bin))
    assert exc.value.code == 2


# ---------------------------------------------------------------------------
# docker_package & docker_runtime tests
# ---------------------------------------------------------------------------


def test_docker_package_fails_closed_on_empty_services() -> None:
    """Empty buildable services list fails closed."""
    with pytest.raises(SystemExit) as exc:
        docker_package.extract_build_services({"services": {"postgres": {"image": "postgres:16"}}})
    assert exc.value.code != 0


def test_docker_package_extracts_buildable_services() -> None:
    """Extract only services with a `build` key."""
    found = docker_package.extract_build_services(
        {
            "services": {
                "postgres": {"image": "postgres:16"},
                "gateway-service": {"build": {"context": "."}},
            }
        }
    )
    assert found == ["gateway-service"]


def test_docker_package_resolves_project_scoped_build_image() -> None:
    """Build-only services use Compose's project-scoped default image name."""
    config = {"services": {"gateway-service": {"build": {"context": "."}}}}
    assert docker_package.resolve_image_reference(config, "ci-oci", "gateway-service") == (
        "ci-oci-gateway-service"
    )


def test_docker_package_preserves_explicit_image_reference() -> None:
    """Explicit Compose image names remain unchanged."""
    config = {
        "services": {
            "gateway-service": {
                "build": {"context": "."},
                "image": "registry.example/gateway:ci",
            }
        }
    }
    assert docker_package.resolve_image_reference(config, "ci-oci", "gateway-service") == (
        "registry.example/gateway:ci"
    )


@pytest.mark.parametrize(
    ("service", "expected_script"),
    [
        ("postgres", "/opt/portal-infra/postgres_init.py"),
        ("admin-db-init", "/opt/portal-infra/postgres_init.py"),
        ("kafka-init", "/opt/portal-infra/kafka_init.py"),
        ("minio-init", "/opt/portal-infra/minio_init.py"),
    ],
)
def test_docker_package_checks_infra_init_services_with_python(
    service: str, expected_script: str
) -> None:
    """Infra/init buildable services verify python3 and their /opt/portal-infra script."""
    script = docker_package.check_script_for_service(service)
    assert "python3 --version" in script
    assert expected_script in script
    assert "/app/bin/" not in script


def test_docker_package_verify_handles_infra_init_services(monkeypatch: Any) -> None:
    """verify_docker_package: shell checks for infra/init, tar inspection for Distroless."""
    from portal_tools.delivery._common import TarMember

    compose_payload = {
        "services": {
            "postgres": {"build": {"context": "../.."}},
            "admin-db-init": {"build": {"context": "../.."}},
            "kafka-init": {"build": {"context": "../.."}},
            "minio-init": {"build": {"context": "../.."}},
            "gateway-service": {"build": {"context": "../.."}},
            "audit-migration": {"build": {"context": "../.."}},
        }
    }
    docker_scripts: dict[str, str] = {}
    inspected_images: list[str] = []
    tar_inspected: list[str] = []

    def fake_inspect_tar(image: str) -> list[TarMember]:
        tar_inspected.append(image)
        if "gateway-service" in image:
            return [
                TarMember("opt/java/bin/java", 0o755, 100, "a" * 64),
                TarMember("app/main-class", 0o444, 50, "b" * 64),
                TarMember("app/lib/healthcheck-0.1.0.jar", 0o644, 100, "d" * 64),
                TarMember("app/lib/gateway-service-0.1.0.jar", 0o644, 500, "c" * 64),
            ]
        if "audit-migration" in image:
            return [
                TarMember("opt/java/bin/java", 0o755, 100, "a" * 64),
                TarMember("app/migration-lib/migration-runner-0.1.0.jar", 0o644, 500, "e" * 64),
                TarMember("app/lib/audit-service-0.1.0.jar", 0o644, 500, "f" * 64),
            ]
        return []

    def fake_run_capture(cmd: list[str], **_kwargs: Any) -> subprocess.CompletedProcess[str]:
        if "config" in cmd:
            return subprocess.CompletedProcess(
                args=cmd, returncode=0, stdout=json.dumps(compose_payload), stderr=""
            )
        if cmd[:3] == ["docker", "image", "inspect"]:
            image = cmd[3]
            inspected_images.append(image)
            return subprocess.CompletedProcess(
                args=cmd, returncode=0, stdout=f"sha256:{image}\n", stderr=""
            )
        if cmd[:2] == ["docker", "run"]:
            image = cmd[cmd.index("--entrypoint") + 2]
            docker_scripts[image] = cmd[-1]
            return subprocess.CompletedProcess(args=cmd, returncode=0, stdout="", stderr="")
        raise AssertionError(f"unexpected command: {cmd}")

    monkeypatch.setattr(docker_package, "run_capture", fake_run_capture)
    monkeypatch.setattr(docker_package, "inspect_image_tar_members", fake_inspect_tar)
    docker_package.verify_docker_package(project="ci-oci")

    assert inspected_images == [
        "ci-oci-postgres",
        "ci-oci-admin-db-init",
        "ci-oci-kafka-init",
        "ci-oci-minio-init",
        "ci-oci-gateway-service",
        "ci-oci-audit-migration",
    ]
    # infra/init services use shell checks
    assert "/opt/portal-infra/postgres_init.py" in docker_scripts["ci-oci-postgres"]
    assert "/opt/portal-infra/postgres_init.py" in docker_scripts["ci-oci-admin-db-init"]
    assert "/opt/portal-infra/kafka_init.py" in docker_scripts["ci-oci-kafka-init"]
    assert "/opt/portal-infra/minio_init.py" in docker_scripts["ci-oci-minio-init"]
    # Distroless services must NOT use /bin/sh — use tar inspection only
    assert "ci-oci-gateway-service" not in docker_scripts, "gateway-service must not use /bin/sh"
    assert "ci-oci-audit-migration" not in docker_scripts, "audit-migration must not use /bin/sh"
    assert "ci-oci-gateway-service" in tar_inspected
    assert "ci-oci-audit-migration" in tar_inspected


def test_docker_package_verify_distroless_rejects_missing_healthcheck_jar(
    monkeypatch: Any,
) -> None:
    """verify_distroless_package fails closed when healthcheck jar is absent."""
    from portal_tools.delivery._common import TarMember
    members = [
        TarMember("opt/java/bin/java", 0o755, 100, "a" * 64),
        TarMember("app/main-class", 0o444, 50, "b" * 64),
        TarMember("app/lib/gateway-service-0.1.0.jar", 0o644, 500, "c" * 64),
        # healthcheck jar intentionally absent
    ]
    monkeypatch.setattr(docker_package, "inspect_image_tar_members", lambda _img: members)
    with pytest.raises(SystemExit) as exc:
        docker_package.verify_distroless_package("img-gateway-service", "gateway-service")
    assert exc.value.code != 0


def test_docker_package_verify_distroless_rejects_missing_main_class(
    monkeypatch: Any,
) -> None:
    """verify_distroless_package fails closed when app/main-class is absent."""
    from portal_tools.delivery._common import TarMember
    members = [
        TarMember("opt/java/bin/java", 0o755, 100, "a" * 64),
        TarMember("app/lib/healthcheck-0.1.0.jar", 0o644, 100, "d" * 64),
        TarMember("app/lib/gateway-service-0.1.0.jar", 0o644, 500, "c" * 64),
        # app/main-class intentionally absent
    ]
    monkeypatch.setattr(docker_package, "inspect_image_tar_members", lambda _img: members)
    with pytest.raises(SystemExit) as exc:
        docker_package.verify_distroless_package("img-gateway-service", "gateway-service")
    assert exc.value.code != 0


def test_docker_package_verify_distroless_passes_valid_jvm_image(
    monkeypatch: Any,
) -> None:
    """verify_distroless_package passes for a fully compliant JVM app image."""
    from portal_tools.delivery._common import TarMember
    members = [
        TarMember("opt/java/bin/java", 0o755, 100, "a" * 64),
        TarMember("app/main-class", 0o444, 50, "b" * 64),
        TarMember("app/lib/healthcheck-0.1.0.jar", 0o644, 100, "d" * 64),
        TarMember("app/lib/gateway-service-0.1.0.jar", 0o644, 500, "c" * 64),
    ]
    monkeypatch.setattr(docker_package, "inspect_image_tar_members", lambda _img: members)
    docker_package.verify_distroless_package("img-gateway-service", "gateway-service")  # must not raise


def test_inspect_image_tar_members_rejects_shell_in_distroless(
    monkeypatch: Any,
) -> None:
    """inspect_image_tar_members fails closed when bin/sh is found in the image."""
    import io
    import subprocess as sp
    import tarfile as tf_mod

    from portal_tools.delivery._common import inspect_image_tar_members

    def fake_run(cmd: list[str], **kwargs: Any) -> sp.CompletedProcess[str]:
        if cmd[:2] == ["docker", "create"]:
            r: sp.CompletedProcess[str] = sp.CompletedProcess(cmd, 0, "fake-ctr\n", "")
            return r
        if cmd[:2] == ["docker", "rm"]:
            return sp.CompletedProcess(cmd, 0, "", "")
        raise AssertionError(f"unexpected: {cmd}")

    buf = io.BytesIO()
    with tf_mod.open(fileobj=buf, mode="w") as tf:
        for name in ["opt/java/bin/java", "bin/sh", "app/main-class"]:
            data = b"x" * 10
            info = tf_mod.TarInfo(name=name)
            info.size = len(data)
            tf.addfile(info, io.BytesIO(data))
    buf.seek(0)

    class _FakePopen:
        stdout = buf
        returncode = 0
        def wait(self) -> int:
            return 0

    monkeypatch.setattr(sp, "run", fake_run)
    monkeypatch.setattr(sp, "Popen", lambda *_a, **_kw: _FakePopen())

    with pytest.raises(SystemExit) as exc:
        inspect_image_tar_members("img-gateway-service")
    assert exc.value.code != 0


def test_docker_runtime_validates_hardened_container() -> None:
    """Valid hardened container payload passes and missing invariants fail closed."""
    valid_container: dict[str, Any] = {
        "State": {"Running": True, "Health": {"Status": "healthy"}},
        "Config": {
            "User": "65532:65532",
            "Healthcheck": {"Test": ["CMD", "/opt/java/bin/java", "-cp", "/app/lib/*",
                                     "com.subhrodip.placementportal.health.Healthcheck"]},
            "Env": ["JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=75.0"],
        },
        "HostConfig": {
            "ReadonlyRootfs": True,
            "CapDrop": ["ALL"],
            "SecurityOpt": ["no-new-privileges:true"],
        },
    }
    docker_runtime.validate_runtime_container("gateway-service", valid_container)

    broken = json.loads(json.dumps(valid_container))
    broken["HostConfig"]["ReadonlyRootfs"] = False
    with pytest.raises(SystemExit) as exc:
        docker_runtime.validate_runtime_container("gateway-service", broken)
    assert exc.value.code != 0


# ---------------------------------------------------------------------------
# migration_boundaries tests
# ---------------------------------------------------------------------------


@pytest.mark.parametrize(
    "stderr",
    [
        "ERROR:  permission denied for table flyway_schema_history\n",
        "ERROR:  must be owner of table privacy_audit\n",
    ],
)
def test_expect_runtime_denied_passes_on_permission_or_owner_error(
    monkeypatch: Any, stderr: str
) -> None:
    """_expect_runtime_denied passes when PostgreSQL denies the DDL due to role/ownership."""

    def fake_run(*_args: Any, **_kwargs: Any) -> subprocess.CompletedProcess[str]:
        return subprocess.CompletedProcess(args=[], returncode=1, stdout="", stderr=stderr)

    monkeypatch.setattr(subprocess, "run", fake_run)
    migration_boundaries._expect_runtime_denied(
        ["docker", "compose", "-p", "proj"],
        "placement",
        "audit",
        "audit",
        "alter table public.privacy_audit disable trigger privacy_audit_append_only",
    )


@pytest.mark.parametrize(
    ("returncode", "stderr"),
    [
        (0, ""),
        (1, 'ERROR:  relation "public.flyway_schema_history" does not exist\n'),
        (2, "psql: error: connection to server failed\n"),
    ],
)
def test_expect_runtime_denied_fails_closed_on_success_or_non_denial_error(
    monkeypatch: Any, returncode: int, stderr: str
) -> None:
    """_expect_runtime_denied rejects rc=0 and non-denial errors like missing tables."""

    def fake_run(*_args: Any, **_kwargs: Any) -> subprocess.CompletedProcess[str]:
        return subprocess.CompletedProcess(
            args=[], returncode=returncode, stdout="", stderr=stderr
        )

    monkeypatch.setattr(subprocess, "run", fake_run)
    with pytest.raises(SystemExit) as exc:
        migration_boundaries._expect_runtime_denied(
            ["docker", "compose", "-p", "proj"],
            "placement",
            "audit",
            "audit",
            "alter table public.flyway_schema_history add column probe text",
        )
    assert exc.value.code != 0


def test_verify_migration_boundaries_passes_and_rejects_does_not_exist(
    monkeypatch: Any,
) -> None:
    """verify_migration_boundaries passes on valid mocks and fails closed on missing objects."""
    boundaries_by_db = {db: (rt, mig) for db, rt, mig in migration_boundaries.MIGRATION_DB_BOUNDARIES}

    def make_fake_run(*, fail_audit_trigger_missing: bool) -> Any:
        def fake_run(cmd: list[str], **_kwargs: Any) -> subprocess.CompletedProcess[str]:
            db = cmd[cmd.index("-d") + 1]
            sql = cmd[-1]
            if "from pg_roles" in sql:
                for rt, mig in boundaries_by_db.values():
                    if f"'{rt}'" in sql:
                        return subprocess.CompletedProcess(
                            args=cmd,
                            returncode=0,
                            stdout=f"{rt}|false|false|false\n{mig}|false|false|false\n",
                            stderr="",
                        )
            if "pg_get_userbyid(datdba)" in sql:
                for cand_db, (_rt, mig) in boundaries_by_db.items():
                    if f"'{cand_db}'" in sql:
                        return subprocess.CompletedProcess(
                            args=cmd, returncode=0, stdout=f"{mig}\n", stderr=""
                        )
            if "has_database_privilege" in sql:
                return subprocess.CompletedProcess(
                    args=cmd, returncode=0, stdout="false|false\n", stderr=""
                )
            if "disable trigger privacy_audit_append_only" in sql and fail_audit_trigger_missing:
                return subprocess.CompletedProcess(
                    args=cmd,
                    returncode=1,
                    stdout="",
                    stderr='ERROR:  trigger "privacy_audit_append_only" for table "privacy_audit" does not exist\n',
                )
            if sql.startswith("begin; set local role"):
                return subprocess.CompletedProcess(
                    args=cmd,
                    returncode=1,
                    stdout="",
                    stderr=f"ERROR:  must be owner of relation in {db}\n",
                )
            raise AssertionError(f"unexpected psql query: {cmd}")

        return fake_run

    monkeypatch.setattr(subprocess, "run", make_fake_run(fail_audit_trigger_missing=False))
    migration_boundaries.verify_migration_boundaries(
        project="test-proj", compose_file="compose.yaml", postgres_user="placement"
    )

    monkeypatch.setattr(subprocess, "run", make_fake_run(fail_audit_trigger_missing=True))
    with pytest.raises(SystemExit) as exc:
        migration_boundaries.verify_migration_boundaries(
            project="test-proj", compose_file="compose.yaml", postgres_user="placement"
        )
    assert exc.value.code != 0
