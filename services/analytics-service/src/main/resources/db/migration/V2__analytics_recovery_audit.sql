create table analytics_projection_state (
    institution_id uuid primary key,
    rebuild_state varchar(16) not null,
    active_rebuilds integer not null default 0 check (active_rebuilds >= 0),
    updated_at timestamptz not null default now()
);

create table analytics_operation_audit (
    audit_id uuid primary key,
    operation varchar(16) not null,
    institution_id uuid not null,
    event_id uuid,
    correlation_id uuid,
    issuer text not null,
    subject text not null,
    reason text not null,
    outcome varchar(32) not null,
    created_at timestamptz not null default now()
);

create function analytics_reject_audit_mutation() returns trigger language plpgsql as $$
begin
    raise exception 'analytics operation audit is append-only';
end;
$$;

create trigger analytics_operation_audit_append_only
before update or delete on analytics_operation_audit
for each row execute function analytics_reject_audit_mutation();

create trigger analytics_operation_audit_no_truncate
before truncate on analytics_operation_audit
for each statement execute function analytics_reject_audit_mutation();
