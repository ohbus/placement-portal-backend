import {
  GeneratedAdminApiClient,
  type AdminApiTransport,
  type AuditResponse,
  type AuditQuery,
  type ControlPlaneResponse,
  type ReplayResponse,
} from './generated/admin-api';

export type { AuditResponse, AuditQuery, ControlPlaneResponse, ReplayResponse } from './generated/admin-api';

/** Typed client for the provider-only BFF routes; no business or privacy payloads cross the UI boundary. */
export class ControlPlaneClient {
  private readonly generated: GeneratedAdminApiClient;

  constructor() {
    const transport: AdminApiTransport = {
      request: async <T>(path: string, init: RequestInit = {}) => {
        const response = await fetch(path, { ...init, credentials: 'include' });
        if (!response.ok) throw new Error(`admin API request failed (${response.status})`);
        return response.json() as Promise<T>;
      },
    };
    this.generated = new GeneratedAdminApiClient(transport);
  }

  health(): Promise<ControlPlaneResponse> { return this.generated.getProviderServiceHealth(); }
  kafka(): Promise<ControlPlaneResponse> { return this.generated.getProviderKafkaStatus(); }
  kpis(): Promise<ControlPlaneResponse> { return this.generated.getProviderKpiStatus(); }
  dashboards(): Promise<ControlPlaneResponse> { return this.generated.getProviderDashboards(); }
  scope(institutionId: string): Promise<ControlPlaneResponse> { return this.generated.getProviderVisibleScope(institutionId); }

  async audit(from: string, to: string, limit = 100, filters: Omit<AuditQuery, 'from' | 'to' | 'limit'> = {}): Promise<AuditResponse> {
    if (!from || !to || !Number.isInteger(limit) || limit < 1 || limit > 100) {
      throw new Error('audit query must use bounded time and page parameters');
    }
    return this.generated.searchProviderAudit({ from, to, limit, ...filters });
  }

  async replay(dlqRecordId: string, idempotencyKey: string, scope = 'GLOBAL_PROVIDER', institutionId?: string): Promise<ReplayResponse> {
    if (!dlqRecordId || !idempotencyKey || !['GLOBAL_PROVIDER', 'INSTITUTION'].includes(scope)
      || (scope === 'INSTITUTION' && !institutionId) || (scope === 'GLOBAL_PROVIDER' && institutionId)) {
      throw new Error('replay command must include a bounded scope and record identifier');
    }
    return this.generated.replayDeadLetter(dlqRecordId, idempotencyKey, scope, institutionId);
  }
}
