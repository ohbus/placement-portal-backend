export type ControlPlaneResponse = Readonly<Record<string, string>>;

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
}
