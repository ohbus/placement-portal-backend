create table if not exists privacy_governance_records (
    operation_id uuid primary key,
    operation varchar(80) not null,
    institution_id uuid not null,
    record_json text not null,
    actor_subject_hash varchar(128) not null,
    reason_hash varchar(128) not null,
    recorded_at timestamptz not null
);

create index if not exists privacy_governance_records_scope_idx
    on privacy_governance_records (institution_id, operation, recorded_at);

drop trigger if exists privacy_governance_append_only on privacy_governance_records;
create trigger privacy_governance_append_only
before update or delete on privacy_governance_records
for each row execute function privacy_append_only_guard();
