create table analytics_events (
    event_id uuid primary key,
    institution_id uuid not null,
    event_type varchar(160) not null,
    occurred_at timestamptz not null,
    correlation_id uuid not null,
    payload jsonb not null,
    processed boolean not null default false,
    created_at timestamptz not null default now()
);

create table analytics_kpis (
    institution_id uuid not null,
    kpi_id varchar(120) not null,
    value numeric(20, 4) not null default 0,
    last_event_at timestamptz,
    freshness varchar(16) not null default 'NEVER',
    last_event_id uuid,
    primary key (institution_id, kpi_id)
);

create table analytics_dlq (
    event_id uuid primary key,
    institution_id uuid not null,
    payload jsonb not null,
    reason varchar(160) not null,
    created_at timestamptz not null default now()
);

create index analytics_events_institution_time on analytics_events (institution_id, occurred_at);
