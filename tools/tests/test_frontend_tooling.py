"""Unit and parity tests for portal_tools.frontend."""

from __future__ import annotations

import json
import shutil
import subprocess
import sys
from pathlib import Path

import pytest

from portal_tools.frontend.check_material import check_material
from portal_tools.frontend.check_runtime import check_runtime
from portal_tools.frontend.generate_client import generate_client, render_admin_client

REPO_ROOT = Path(__file__).resolve().parents[2]
ADMIN_FRONTEND = REPO_ROOT / "services/admin-service/frontend"
OPENAPI_CONTRACT = REPO_ROOT / "contracts/openapi/v1/openapi.yaml"


def _copy_admin_frontend(tmp_path: Path) -> tuple[Path, Path]:
    """Create an isolated frontend + contract tree under tmp_path."""
    contract_path = tmp_path / "contracts/openapi/v1/openapi.yaml"
    contract_path.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(OPENAPI_CONTRACT, contract_path)

    frontend_dir = tmp_path / "services/admin-service/frontend"
    (frontend_dir / "src/generated").mkdir(parents=True, exist_ok=True)
    shutil.copy2(ADMIN_FRONTEND / "package.json", frontend_dir / "package.json")
    shutil.copy2(ADMIN_FRONTEND / "src/main.ts", frontend_dir / "src/main.ts")
    shutil.copy2(
        ADMIN_FRONTEND / "src/control-plane-client.ts",
        frontend_dir / "src/control-plane-client.ts",
    )
    shutil.copy2(
        ADMIN_FRONTEND / "src/generated/admin-api.ts",
        frontend_dir / "src/generated/admin-api.ts",
    )
    return frontend_dir, contract_path


def test_generate_client_matches_checked_in_admin_api() -> None:
    """Verify generated TypeScript output matches the checked-in admin-api.ts byte-for-byte."""
    rendered, digest = render_admin_client(OPENAPI_CONTRACT.read_bytes())
    checked_in = (ADMIN_FRONTEND / "src/generated/admin-api.ts").read_text(encoding="utf-8")
    assert rendered == checked_in
    assert f"Generated from OpenAPI SHA-256: {digest}" in checked_in


def test_generate_client_writes_output_in_isolated_tree(tmp_path: Path) -> None:
    """Verify generate_client writes src/generated/admin-api.ts under frontend_dir."""
    frontend_dir, contract_path = _copy_admin_frontend(tmp_path)
    target = frontend_dir / "src/generated/admin-api.ts"
    target.unlink()

    digest = generate_client(frontend_dir=frontend_dir, contract_path=contract_path)
    assert target.is_file()
    assert f"Generated from OpenAPI SHA-256: {digest}" in target.read_text(encoding="utf-8")


def test_generate_client_fails_on_missing_operation() -> None:
    """Fail closed when a required admin operationId is absent."""
    minimal_openapi = b"paths:\n  /admin/audit:\n    get:\n      operationId: searchProviderAudit\n"
    with pytest.raises(ValueError, match="OpenAPI contract is missing admin operations"):
        render_admin_client(minimal_openapi)


def test_generate_client_fails_on_method_mismatch() -> None:
    """Fail closed when an admin operation uses the wrong HTTP method."""
    bad_openapi = (
        b"paths:\n"
        b"  /admin/audit:\n    get:\n      operationId: searchProviderAudit\n"
        b"  /admin/control-plane/health:\n    get:\n      operationId: getProviderServiceHealth\n"
        b"  /admin/control-plane/kafka:\n    get:\n      operationId: getProviderKafkaStatus\n"
        b"  /admin/control-plane/kpis:\n    get:\n      operationId: getProviderKpiStatus\n"
        b"  /admin/control-plane/dashboards:\n    get:\n      operationId: getProviderDashboards\n"
        b"  /admin/control-plane/scope:\n    get:\n      operationId: getProviderVisibleScope\n"
        b"  /admin/reliability/replay:\n    get:\n      operationId: replayDeadLetter\n"
    )
    with pytest.raises(ValueError, match="admin OpenAPI methods changed"):
        render_admin_client(bad_openapi)


def test_check_material_passes_on_real_frontend() -> None:
    """Verify check_material passes on the repository admin frontend."""
    check_material(frontend_dir=ADMIN_FRONTEND, contract_path=OPENAPI_CONTRACT)


def test_check_material_fails_on_stale_digest(tmp_path: Path) -> None:
    """Fail closed when generated admin-api.ts SHA-256 does not match openapi.yaml."""
    frontend_dir, contract_path = _copy_admin_frontend(tmp_path)
    generated_path = frontend_dir / "src/generated/admin-api.ts"
    generated_path.write_text(
        generated_path.read_text(encoding="utf-8").replace(
            "Generated from OpenAPI SHA-256: ",
            "Generated from OpenAPI SHA-256: 0000000000000000",
        ),
        encoding="utf-8",
    )
    with pytest.raises(ValueError, match="generated admin client is stale"):
        check_material(frontend_dir=frontend_dir, contract_path=contract_path)


def test_check_material_fails_on_body_drift_with_matching_digest(tmp_path: Path) -> None:
    """Fail closed when admin-api.ts body drifts even if the SHA-256 comment matches."""
    frontend_dir, contract_path = _copy_admin_frontend(tmp_path)
    generated_path = frontend_dir / "src/generated/admin-api.ts"
    generated_path.write_text(
        generated_path.read_text(encoding="utf-8").replace(
            "provider-dlq-replay",
            "provider-dlq-tampered",
        ),
        encoding="utf-8",
    )
    with pytest.raises(ValueError, match="generated admin client is stale"):
        check_material(frontend_dir=frontend_dir, contract_path=contract_path)


def test_shallow_frontend_dir_fails_with_value_error() -> None:
    """Fail closed with ValueError instead of IndexError for shallow directories."""
    with pytest.raises(ValueError, match="shallow directory"):
        generate_client(frontend_dir=Path("/"))
    with pytest.raises(ValueError, match="shallow directory"):
        check_material(frontend_dir=Path("/"))


def test_check_material_fails_on_forbidden_route(tmp_path: Path) -> None:
    """Fail closed when a business mutation route appears in the admin UI."""
    frontend_dir, contract_path = _copy_admin_frontend(tmp_path)
    main_path = frontend_dir / "src/main.ts"
    main_path.write_text(
        main_path.read_text(encoding="utf-8") + "\n// /students\n",
        encoding="utf-8",
    )
    with pytest.raises(ValueError, match="business mutation route"):
        check_material(frontend_dir=frontend_dir, contract_path=contract_path)


def test_check_material_fails_on_missing_material_dependency(tmp_path: Path) -> None:
    """Fail closed when @angular/material is removed from package.json."""
    frontend_dir, contract_path = _copy_admin_frontend(tmp_path)
    pkg_path = frontend_dir / "package.json"
    pkg = json.loads(pkg_path.read_text(encoding="utf-8"))
    del pkg["dependencies"]["@angular/material"]
    pkg_path.write_text(json.dumps(pkg), encoding="utf-8")

    with pytest.raises(ValueError, match="@angular/material"):
        check_material(frontend_dir=frontend_dir, contract_path=contract_path)


def test_check_material_fails_on_missing_accessibility_marker(tmp_path: Path) -> None:
    """Fail closed when an accessibility marker is removed from main.ts."""
    frontend_dir, contract_path = _copy_admin_frontend(tmp_path)
    main_path = frontend_dir / "src/main.ts"
    main_path.write_text(
        main_path.read_text(encoding="utf-8").replace('role="alert"', ""),
        encoding="utf-8",
    )
    with pytest.raises(ValueError, match="accessibility marker"):
        check_material(frontend_dir=frontend_dir, contract_path=contract_path)


def test_check_runtime_passes_on_real_frontend() -> None:
    """Verify check_runtime passes on the repository admin frontend."""
    check_runtime(frontend_dir=ADMIN_FRONTEND)


def test_check_runtime_fails_on_missing_dependency_guard(tmp_path: Path) -> None:
    """Fail closed when Promise.allSettled guard is removed from main.ts."""
    frontend_dir, _ = _copy_admin_frontend(tmp_path)
    main_path = frontend_dir / "src/main.ts"
    main_path.write_text(
        main_path.read_text(encoding="utf-8").replace("Promise.allSettled", "Promise.all"),
        encoding="utf-8",
    )
    with pytest.raises(ValueError, match="Promise.allSettled"):
        check_runtime(frontend_dir=frontend_dir)


def test_check_runtime_fails_on_missing_mfa_guard(tmp_path: Path) -> None:
    """Fail closed when MFA fail-closed marker is removed from main.ts."""
    frontend_dir, _ = _copy_admin_frontend(tmp_path)
    main_path = frontend_dir / "src/main.ts"
    main_path.write_text(
        main_path.read_text(encoding="utf-8").replace("recent MFA is required", "optional"),
        encoding="utf-8",
    )
    with pytest.raises(ValueError, match="MFA fail-closed marker"):
        check_runtime(frontend_dir=frontend_dir)


def test_check_runtime_fails_on_missing_idempotent_transport(tmp_path: Path) -> None:
    """Fail closed when credentials: 'include' is removed from control-plane-client.ts."""
    frontend_dir, _ = _copy_admin_frontend(tmp_path)
    client_path = frontend_dir / "src/control-plane-client.ts"
    client_path.write_text(
        client_path.read_text(encoding="utf-8").replace("credentials: 'include'", ""),
        encoding="utf-8",
    )
    with pytest.raises(ValueError, match="authenticated idempotent transport"):
        check_runtime(frontend_dir=frontend_dir)


@pytest.mark.parametrize(
    "module_name",
    [
        "portal_tools.frontend.check_material",
        "portal_tools.frontend.check_runtime",
        "portal_tools.frontend.generate_client",
    ],
)
def test_cli_entrypoints_use_cwd_and_fail_closed(tmp_path: Path, module_name: str) -> None:
    """Verify module CLI entrypoints succeed in an isolated frontend and fail closed in an empty dir."""
    frontend_dir, _ = _copy_admin_frontend(tmp_path / "ok")
    empty_dir = tmp_path / "empty"
    empty_dir.mkdir()

    ok_proc = subprocess.run(
        [sys.executable, "-m", module_name],
        cwd=frontend_dir,
        capture_output=True,
        text=True,
        check=False,
    )
    assert ok_proc.returncode == 0, ok_proc.stderr

    fail_proc = subprocess.run(
        [sys.executable, "-m", module_name],
        cwd=empty_dir,
        capture_output=True,
        text=True,
        check=False,
    )
    assert fail_proc.returncode != 0
    assert "error:" in fail_proc.stderr
