export type ControlPlaneResponse = Readonly<Record<string, string>>;
export type ReplayResponse = Readonly<{ status: string; commandId: string; correlationId: string }>;
export type AuditResponse = Readonly<{ scope: string; items: readonly unknown[]; nextCursor: string }>;

/** Typed client for the provider-only BFF routes; no business or privacy payloads cross the UI boundary. */
export class ControlPlaneClient {
  private async read(path: string): Promise<ControlPlaneResponse> {
    const response = await fetch(`/api/v1/admin/control-plane/${path}`, {
      credentials: 'include',
      headers: { 'X-Access-Reason': 'provider-control-plane' },
    });
    if (!response.ok) throw new Error(`control-plane request failed (${response.status})`);
    return response.json() as Promise<ControlPlaneResponse>;
  }

  health(): Promise<ControlPlaneResponse> { return this.read('health'); }
  kafka(): Promise<ControlPlaneResponse> { return this.read('kafka'); }
  kpis(): Promise<ControlPlaneResponse> { return this.read('kpis'); }
  dashboards(): Promise<ControlPlaneResponse> { return this.read('dashboards'); }
  scope(institutionId: string): Promise<ControlPlaneResponse> {
    return this.read(`scope?institutionId=${encodeURIComponent(institutionId)}`);
  }

  async audit(from: string, to: string, limit = 100): Promise<AuditResponse> {
    if (!from || !to || !Number.isInteger(limit) || limit < 1 || limit > 100) {
      throw new Error('audit query must use bounded time and page parameters');
    }
    const query = new URLSearchParams({ from, to, limit: String(limit) });
    const response = await fetch(`/api/v1/admin/audit?${query}`, {
      credentials: 'include',
      headers: { 'X-Access-Reason': 'provider-audit-review' },
    });
    if (!response.ok) throw new Error(`audit request failed (${response.status})`);
    return response.json() as Promise<AuditResponse>;
  }

  async replay(dlqRecordId: string, idempotencyKey: string, scope = 'GLOBAL_PROVIDER', institutionId?: string): Promise<ReplayResponse> {
    if (!dlqRecordId || !idempotencyKey || !['GLOBAL_PROVIDER', 'INSTITUTION'].includes(scope)
      || (scope === 'INSTITUTION' && !institutionId) || (scope === 'GLOBAL_PROVIDER' && institutionId)) {
      throw new Error('replay command must include a bounded scope and record identifier');
    }
    const response = await fetch('/api/v1/admin/reliability/replay', {
      method: 'POST',
      credentials: 'include',
      headers: {
        'Content-Type': 'application/json',
        'X-Access-Reason': 'provider-dlq-replay',
        'Idempotency-Key': idempotencyKey,
        'X-Correlation-Id': crypto.randomUUID(),
      },
      body: JSON.stringify({ dlqRecordId, scope, ...(institutionId ? { institutionId } : {}) }),
    });
    if (!response.ok) throw new Error(`replay request failed (${response.status})`);
    return response.json() as Promise<ReplayResponse>;
  }
}
