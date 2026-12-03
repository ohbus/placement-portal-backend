import { bootstrapApplication } from '@angular/platform-browser';
import { Component, computed, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatToolbarModule } from '@angular/material/toolbar';
import { ControlPlaneClient, type AuditResponse, type ControlPlaneResponse } from './control-plane-client';

type Card = { title: string; value: string; detail: string };

@Component({
  selector: 'app-root',
  standalone: true,
  imports: [MatButtonModule, MatCardModule, MatFormFieldModule, MatInputModule, MatToolbarModule],
  template: `
    <main>
      <mat-toolbar class="app-toolbar">
        <div><h1>Provider control plane</h1><p class="subtitle">Operational visibility for authorized provider operators.</p></div>
        <span class="badge" [class.warn]="!loaded()">{{ loaded() ? 'Live scope' : 'Checking access' }}</span>
        <span class="badge" [class.warn]="!mfaReady()" role="status">{{ mfaReady() ? 'MFA recent' : 'MFA required' }}</span>
      </mat-toolbar>
      <section class="scope" aria-labelledby="scope-heading">
        <h2 id="scope-heading">Visible institution scope</h2>
        <div class="scope-row"><mat-form-field appearance="outline"><mat-label>Institution UUID</mat-label><input matInput id="institution" [value]="institution()" (input)="institution.set($any($event.target).value)" autocomplete="off" /></mat-form-field><button mat-flat-button color="primary" type="button" (click)="loadScope()">Check scope</button></div>
        @if (scope()) { <p class="detail" role="status">{{ scope() }}</p> }
      </section>
      <section class="scope" aria-labelledby="replay-heading">
        <h2 id="replay-heading">Authorized DLQ replay</h2>
        <div class="scope-row"><mat-form-field appearance="outline"><mat-label>DLQ record UUID</mat-label><input matInput id="event-id" [value]="eventId()" (input)="eventId.set($any($event.target).value)" autocomplete="off" /></mat-form-field><button mat-flat-button color="primary" type="button" [disabled]="!mfaReady()" (click)="replay()">Replay event</button></div>
        @if (replayStatus()) { <p class="detail" role="status">{{ replayStatus() }}</p> }
      </section>
      <section class="grid" aria-label="Provider controls">
        @for (card of cards(); track card.title) { <mat-card class="card"><mat-card-header><mat-card-title>{{ card.title }}</mat-card-title></mat-card-header><mat-card-content><p class="value">{{ card.value }}</p><p class="detail">{{ card.detail }}</p></mat-card-content></mat-card> }
      </section>
      @if (error()) { <p class="error" role="alert">{{ error() }}</p> }
    </main>
  `,
})
class AppComponent {
  private readonly client = new ControlPlaneClient();
  readonly institution = signal('');
  readonly scope = signal('');
  readonly eventId = signal('');
  readonly replayStatus = signal('');
  readonly cards = signal<Card[]>([
    { title: 'Service health', value: 'Loading…', detail: 'Health and readiness remain outside business mutation controls.' },
    { title: 'Broker / DLQ', value: 'Loading…', detail: 'DLQ replay is a separately authorized operation.' },
    { title: 'KPI freshness', value: 'Loading…', detail: 'Non-PII projections only.' },
    { title: 'Dashboards', value: 'Loading…', detail: 'Grafana links preserve the visible scope.' },
  ]);
  readonly error = signal('');
  readonly loaded = signal(false);
  readonly mfaAssurance = signal('UNKNOWN');
  readonly mfaReady = computed(() => this.mfaAssurance() === 'MFA_RECENT');

  constructor() { void this.load(); }

  async loadScope(): Promise<void> {
    const id = this.institution().trim();
    if (!id) { this.scope.set('Enter an institution UUID to check scope.'); return; }
    try { const body = await this.client.scope(id); this.scope.set(body.scope ?? 'No visible scope'); }
    catch { this.scope.set('Scope unavailable; authorization failed closed.'); }
  }

  async replay(): Promise<void> {
    if (!this.mfaReady()) { this.replayStatus.set('Replay unavailable; recent MFA is required.'); return; }
    const id = this.eventId().trim();
    if (!id) { this.replayStatus.set('Enter an event UUID to replay.'); return; }
    try {
      const body = await this.client.replay(id, `ui-replay-${crypto.randomUUID()}`);
      this.replayStatus.set(`${body.status}: ${body.commandId}`);
    } catch { this.replayStatus.set('Replay unavailable; authorization or dependency checks failed closed.'); }
  }

  async load(): Promise<void> {
    const to = new Date().toISOString();
    const from = new Date(Date.now() - 24 * 60 * 60 * 1000).toISOString();
    const results = await Promise.allSettled([
      this.client.health(), this.client.kafka(), this.client.kpis(), this.client.dashboards(), this.client.audit(from, to),
    ]);
    const value = <T>(index: number): T | undefined => {
      const result = results[index];
      return result?.status === 'fulfilled' ? result.value as T : undefined;
    };
    const health = value<ControlPlaneResponse>(0);
    const kafka = value<ControlPlaneResponse>(1);
    const kpis = value<ControlPlaneResponse>(2);
    const dashboards = value<ControlPlaneResponse>(3);
    const audit = value<AuditResponse>(4);
    this.mfaAssurance.set(health?.mfaAssurance ?? 'UNKNOWN');
    this.cards.set([
      { title: 'Service health', value: health?.status ?? 'UNAVAILABLE', detail: health?.source ?? 'dependency unavailable' },
      { title: 'Broker / DLQ', value: kafka?.status ?? 'UNAVAILABLE', detail: kafka?.dlq ?? 'dependency unavailable' },
      { title: 'KPI freshness', value: kpis?.status ?? 'UNAVAILABLE', detail: kpis?.scope ?? 'dependency unavailable' },
      { title: 'Dashboards', value: dashboards?.grafanaPath ?? 'Unavailable', detail: dashboards?.scope ?? 'dependency unavailable' },
      { title: 'Audit evidence', value: audit ? String(audit.items.length) : 'UNAVAILABLE', detail: audit?.scope ?? 'dependency unavailable' },
    ]);
    if (results.some(result => result.status === 'rejected')) {
      this.error.set('Some control-plane dependencies are unavailable; failed checks remain fail-closed.');
    } else {
      this.error.set('');
    }
    this.loaded.set(results.every(result => result.status === 'fulfilled'));
  }
}

bootstrapApplication(AppComponent).catch(() => undefined);
