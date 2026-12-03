alter table assessment_outbox
    add column if not exists attempts integer not null default 0,
    add column if not exists max_attempts integer not null default 3,
    add column if not exists available_at timestamptz not null default now(),
    add column if not exists retry_status varchar(32) not null default 'PENDING',
    add column if not exists last_error varchar(200);

create index if not exists assessment_outbox_retryable
    on assessment_outbox(retry_status, available_at, created_at)
    where published = false;
