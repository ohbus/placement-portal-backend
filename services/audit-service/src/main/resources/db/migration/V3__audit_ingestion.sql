create table if not exists audit_integrity_heads (
    institution_id uuid primary key,
    last_integrity_hash varchar(128) not null,
    updated_at timestamptz not null
);

create table if not exists audit_events (
    event_id uuid primary key,
    actor_id_hash varchar(128) not null,
    institution_id uuid not null,
    action varchar(120) not null,
    target_id uuid not null,
    outcome varchar(32) not null,
    occurred_at timestamptz not null,
    correlation_id uuid not null,
    reason_hash varchar(128),
    retention_class varchar(80) not null,
    payload_hash varchar(128) not null,
    previous_integrity_hash varchar(128) not null,
    integrity_hash varchar(128) not null,
    created_at timestamptz not null
);

create index if not exists audit_events_scope_idx
    on audit_events (institution_id, occurred_at desc, event_id desc);

create index if not exists audit_events_action_idx
    on audit_events (institution_id, action, occurred_at desc, event_id desc);

create or replace function audit_events_append_only_guard() returns trigger
language plpgsql as $$
begin
    raise exception 'audit events are append-only';
end;
$$;

drop trigger if exists audit_events_append_only on audit_events;
create trigger audit_events_append_only
before update or delete on audit_events
for each row execute function audit_events_append_only_guard();

drop trigger if exists audit_events_append_only_truncate on audit_events;
create trigger audit_events_append_only_truncate
before truncate on audit_events
for each statement execute function audit_events_append_only_guard();
