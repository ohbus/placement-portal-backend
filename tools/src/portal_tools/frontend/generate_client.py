"""Generate the Angular admin API client from the OpenAPI contract."""

from __future__ import annotations

import hashlib
import json
import sys
from dataclasses import dataclass
from pathlib import Path

import yaml

from portal_tools.checks._common import StrictSafeLoader

REQUIRED_OPERATIONS: tuple[str, ...] = (
    "searchProviderAudit",
    "getProviderServiceHealth",
    "getProviderKafkaStatus",
    "getProviderKpiStatus",
    "getProviderDashboards",
    "getProviderVisibleScope",
    "replayDeadLetter",
)

_HTTP_METHODS: frozenset[str] = frozenset(
    {"get", "post", "put", "patch", "delete", "head", "options"}
)


@dataclass(frozen=True)
class AdminOperation:
    """OpenAPI operation metadata needed for admin client generation."""

    operation_id: str
    method: str
    path: str


def _parse_admin_operations(source: str) -> list[AdminOperation]:
    try:
        document = yaml.load(source, Loader=StrictSafeLoader)
    except yaml.YAMLError as exc:
        raise ValueError(f"invalid OpenAPI YAML: {exc}") from exc

    if not isinstance(document, dict):
        return []

    paths = document.get("paths")
    if not isinstance(paths, dict):
        return []

    operations: list[AdminOperation] = []
    for path, path_item in paths.items():
        if not isinstance(path, str) or not path.startswith("/admin/") or not isinstance(path_item, dict):
            continue
        for method, operation in path_item.items():
            if (
                not isinstance(method, str)
                or method.lower() not in _HTTP_METHODS
                or not isinstance(operation, dict)
            ):
                continue
            operation_id = operation.get("operationId")
            if isinstance(operation_id, str) and operation_id:
                operations.append(
                    AdminOperation(
                        operation_id=operation_id,
                        method=method.upper(),
                        path=f"/api/v1{path}",
                    )
                )
    return operations


def _render_method(operation_id: str) -> str:
    if operation_id == "getProviderVisibleScope":
        return (
            f"  {operation_id}(institutionId: string): Promise<ControlPlaneResponse> {{\n"
            "    return this.transport.request<ControlPlaneResponse>(\n"
            "      `${ADMIN_API_ROUTES.getProviderVisibleScope}institutionId=${encodeURIComponent(institutionId)}`,\n"
            "      { headers: { 'X-Access-Reason': 'provider-control-plane' } },\n"
            "    );\n"
            "  }"
        )
    if operation_id == "searchProviderAudit":
        return (
            f"  {operation_id}(query: AuditQuery): Promise<AuditResponse> {{\n"
            "    const params = new URLSearchParams({ from: query.from, to: query.to, limit: String(query.limit) });\n"
            "    for (const [name, value] of Object.entries(query)) {\n"
            "      if (name !== 'from' && name !== 'to' && name !== 'limit' && value) params.set(name, String(value));\n"
            "    }\n"
            "    return this.transport.request<AuditResponse>(`${ADMIN_API_ROUTES.searchProviderAudit}${params}`, {\n"
            "      headers: { 'X-Access-Reason': 'provider-audit-review' },\n"
            "    });\n"
            "  }"
        )
    if operation_id == "replayDeadLetter":
        return (
            f"  {operation_id}(dlqRecordId: string, idempotencyKey: string, scope: string, institutionId?: string): Promise<ReplayResponse> {{\n"
            "    return this.transport.request<ReplayResponse>(ADMIN_API_ROUTES.replayDeadLetter, {\n"
            "      method: 'POST',\n"
            "      headers: {\n"
            "        'Content-Type': 'application/json',\n"
            "        'X-Access-Reason': 'provider-dlq-replay',\n"
            "        'Idempotency-Key': idempotencyKey,\n"
            "        'X-Correlation-Id': crypto.randomUUID(),\n"
            "      },\n"
            "      body: JSON.stringify({ dlqRecordId, scope, ...(institutionId ? { institutionId } : {}) }),\n"
            "    });\n"
            "  }"
        )
    return (
        f"  {operation_id}(): Promise<ControlPlaneResponse> {{\n"
        f"    return this.transport.request<ControlPlaneResponse>(ADMIN_API_ROUTES.{operation_id}, {{\n"
        "      headers: { 'X-Access-Reason': 'provider-control-plane' },\n"
        "    });\n"
        "  }"
    )


def render_admin_client(contract_bytes: bytes) -> tuple[str, str]:
    """Render the TypeScript admin API client and return (content, sha256_digest)."""
    source = contract_bytes.decode("utf-8")
    operations = _parse_admin_operations(source)
    by_id = {op.operation_id: op for op in operations}

    missing = [op_id for op_id in REQUIRED_OPERATIONS if op_id not in by_id]
    if missing:
        raise ValueError(f"OpenAPI contract is missing admin operations: {', '.join(missing)}")

    selected = [by_id[op_id] for op_id in REQUIRED_OPERATIONS]
    if any(
        op.method != ("POST" if op.operation_id == "replayDeadLetter" else "GET")
        for op in selected
    ):
        raise ValueError("admin OpenAPI methods changed; update the generated client mapping")

    digest = hashlib.sha256(contract_bytes).hexdigest()

    route_lines: list[str] = []
    for op in selected:
        query_suffix = "?" if op.operation_id in ("getProviderVisibleScope", "searchProviderAudit") else ""
        resolved_route = f"{op.path}{query_suffix}"
        route_lines.append(f"  {op.operation_id}: {json.dumps(resolved_route)},")
    route_entries = "\n".join(route_lines)
    method_source = "\n\n".join(_render_method(op.operation_id) for op in selected)

    rendered = f"""/* eslint-disable */
/**
 * Generated by tools/src/portal_tools/frontend/generate_client.py from contracts/openapi/v1/openapi.yaml.
 * Generated from OpenAPI SHA-256: {digest}
 * Do not edit this file directly; run `npm run generate:client`.
 */
export type ControlPlaneResponse = Readonly<Record<string, string>>;
export type ReplayResponse = Readonly<{{ status: string; commandId: string; correlationId: string }}>;
export type AuditResponse = Readonly<{{ scope: string; items: readonly unknown[]; nextCursor: string }}>;
export type AuditQuery = Readonly<{{
  from: string;
  to: string;
  limit: number;
  scope?: string;
  institutionId?: string;
  action?: string;
  actor?: string;
  outcome?: string;
  correlation?: string;
  cursor?: string;
}}>;

export const ADMIN_API_ROUTES = {{
{route_entries}
}} as const;

export interface AdminApiTransport {{
  request<T>(path: string, init?: RequestInit): Promise<T>;
}}

export class GeneratedAdminApiClient {{
  constructor(private readonly transport: AdminApiTransport) {{}}

{method_source}
}}
"""
    return rendered, digest


def generate_client(
    frontend_dir: Path | None = None,
    contract_path: Path | None = None,
) -> str:
    """Generate `src/generated/admin-api.ts` under `frontend_dir` and return the OpenAPI SHA-256."""
    resolved_frontend = (frontend_dir or Path.cwd()).resolve()
    if contract_path is not None:
        resolved_contract = contract_path.resolve()
    else:
        if len(resolved_frontend.parents) < 3:
            raise ValueError(
                f"cannot infer OpenAPI contract path from shallow directory: {resolved_frontend}"
            )
        resolved_contract = resolved_frontend.parents[2] / "contracts/openapi/v1/openapi.yaml"
    output_path = resolved_frontend / "src/generated/admin-api.ts"
    contract_bytes = resolved_contract.read_bytes()
    rendered, digest = render_admin_client(contract_bytes)
    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(rendered, encoding="utf-8", newline="\n")
    return digest


def main() -> int:
    """CLI entrypoint for `python -m portal_tools.frontend.generate_client`."""
    try:
        digest = generate_client()
    except (OSError, ValueError) as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 1
    print(f"generated admin client verified against OpenAPI SHA-256 {digest}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
