create table institution_relationships (
    relationship_id uuid primary key,
    institution_id uuid not null references institutions(institution_id),
    related_institution_id uuid not null references institutions(institution_id),
    relationship_type varchar(40) not null check (relationship_type in ('AFFILIATED_WITH', 'OPERATING_AUTHORITY', 'AWARDING_AUTHORITY')),
    active boolean not null default true,
    created_at timestamptz not null,
    unique (institution_id, related_institution_id, relationship_type),
    check (institution_id <> related_institution_id)
);

alter table outbox_events
    add column if not exists correlation_id uuid,
    add column if not exists traceparent varchar(100),
    add column if not exists retryable boolean not null default true,
    add column if not exists max_attempts integer not null default 5,
    add column if not exists retry_status varchar(32) not null default 'PENDING',
    add column if not exists error_code varchar(80),
    add column if not exists error_name varchar(120),
    add column if not exists failure_class varchar(32),
    add column if not exists failed_at timestamptz,
    add column if not exists dead_lettered_at timestamptz;

alter table audit_records
    add column if not exists scope_institution_id uuid references institutions(institution_id);

alter table inbox_events
    add column if not exists attempts integer not null default 0,
    add column if not exists error_code varchar(80),
    add column if not exists error_name varchar(120),
    add column if not exists failure_class varchar(32),
    add column if not exists next_retry_at timestamptz,
    add column if not exists retry_status varchar(32) not null default 'PROCESSED',
    add column if not exists last_failed_at timestamptz;

create index if not exists audit_records_scope_search_idx
    on audit_records (scope_institution_id, action, created_at desc);
