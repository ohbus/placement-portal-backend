create table if not exists audit_retention_decisions (
    decision_id uuid primary key,
    event_id uuid not null references audit_events(event_id),
    institution_id uuid not null,
    hold_id uuid references privacy_holds(hold_id),
    decision varchar(32) not null,
    reason_hash varchar(128) not null,
    evaluated_at timestamptz not null,
    unique (event_id, decision)
);

create index if not exists audit_retention_decisions_scope_idx
    on audit_retention_decisions (institution_id, evaluated_at desc);

create or replace function audit_retention_decisions_append_only_guard() returns trigger
language plpgsql as $$
begin
    raise exception 'audit retention decisions are append-only';
end;
$$;

drop trigger if exists audit_retention_decisions_append_only on audit_retention_decisions;
create trigger audit_retention_decisions_append_only
before update or delete on audit_retention_decisions
for each row execute function audit_retention_decisions_append_only_guard();

drop trigger if exists audit_retention_decisions_append_only_truncate on audit_retention_decisions;
create trigger audit_retention_decisions_append_only_truncate
before truncate on audit_retention_decisions
for each statement execute function audit_retention_decisions_append_only_guard();
