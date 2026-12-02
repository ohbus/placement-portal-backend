import { bootstrapApplication } from '@angular/platform-browser';
import { Component, signal } from '@angular/core';
import { ControlPlaneClient } from './control-plane-client';

type Card = { title: string; value: string; detail: string };

@Component({
  selector: 'app-root',
  standalone: true,
  template: `
    <main>
      <header>
        <div><h1>Provider control plane</h1><p class="subtitle">Operational visibility for authorized provider operators.</p></div>
        <span class="badge" [class.warn]="!loaded()">{{ loaded() ? 'Live scope' : 'Checking access' }}</span>
      </header>
      <section class="scope" aria-labelledby="scope-heading">
        <label id="scope-heading" for="institution">Visible institution scope</label>
        <div class="scope-row"><input id="institution" [value]="institution()" (input)="institution.set($any($event.target).value)" placeholder="Institution UUID" autocomplete="off" /><button type="button" (click)="loadScope()">Check scope</button></div>
        @if (scope()) { <p class="detail" role="status">{{ scope() }}</p> }
      </section>
      <section class="scope" aria-labelledby="replay-heading">
        <label id="replay-heading" for="event-id">Authorized DLQ replay</label>
        <div class="scope-row"><input id="event-id" [value]="eventId()" (input)="eventId.set($any($event.target).value)" placeholder="DLQ record UUID" autocomplete="off" /><button type="button" (click)="replay()">Replay event</button></div>
        @if (replayStatus()) { <p class="detail" role="status">{{ replayStatus() }}</p> }
      </section>
      <section class="grid" aria-label="Provider controls">
        @for (card of cards(); track card.title) { <article class="card"><h2>{{ card.title }}</h2><p class="value">{{ card.value }}</p><p class="detail">{{ card.detail }}</p></article> }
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

  constructor() { void this.load(); }

  async loadScope(): Promise<void> {
    const id = this.institution().trim();
    if (!id) { this.scope.set('Enter an institution UUID to check scope.'); return; }
    try { const body = await this.client.scope(id); this.scope.set(body.scope ?? 'No visible scope'); }
    catch { this.scope.set('Scope unavailable; authorization failed closed.'); }
  }

  async replay(): Promise<void> {
    const id = this.eventId().trim();
    if (!id) { this.replayStatus.set('Enter an event UUID to replay.'); return; }
    try {
      const body = await this.client.replay(id, `ui-replay-${crypto.randomUUID()}`);
      this.replayStatus.set(`${body.status}: ${body.commandId}`);
    } catch { this.replayStatus.set('Replay unavailable; authorization or dependency checks failed closed.'); }
  }

  async load(): Promise<void> {
    try {
      const to = new Date().toISOString();
      const from = new Date(Date.now() - 24 * 60 * 60 * 1000).toISOString();
      const [health, kafka, kpis, dashboards, audit] = await Promise.all([
        this.client.health(), this.client.kafka(), this.client.kpis(), this.client.dashboards(), this.client.audit(from, to),
      ]);
      this.cards.set([
        { title: 'Service health', value: health.status ?? 'UNKNOWN', detail: health.source ?? 'control-plane' },
        { title: 'Broker / DLQ', value: kafka.status ?? 'UNKNOWN', detail: kafka.dlq ?? 'operator check required' },
        { title: 'KPI freshness', value: kpis.status ?? 'UNKNOWN', detail: kpis.scope ?? 'visible institution' },
        { title: 'Dashboards', value: dashboards.grafanaPath ?? 'Unavailable', detail: dashboards.scope ?? 'visible institution' },
        { title: 'Audit evidence', value: String(audit.items.length), detail: audit.scope ?? 'provider scope' },
      ]);
      this.loaded.set(true);
    } catch { this.error.set('Control-plane data is unavailable or your authorization has expired.'); }
  }
}

bootstrapApplication(AppComponent).catch(() => undefined);
