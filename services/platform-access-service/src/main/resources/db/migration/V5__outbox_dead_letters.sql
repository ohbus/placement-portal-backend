create table outbox_dead_letters (
    event_id uuid primary key references outbox_events(event_id),
    original_topic varchar(250) not null,
    event_key varchar(250) not null,
    payload jsonb not null,
    partition integer not null default 0 check (partition >= 0),
    offset_value bigint not null default 0 check (offset_value >= 0),
    attempts integer not null check (attempts >= 1),
    max_attempts integer not null default 5 check (max_attempts >= 1),
    failed_at timestamptz not null,
    error_code varchar(80) not null,
    correlation_id uuid not null,
    traceparent varchar(100),
    dlq_attempts integer not null default 0 check (dlq_attempts >= 0),
    dlq_available_at timestamptz not null default now(),
    dlq_published_at timestamptz,
    dlq_status varchar(32) not null default 'PENDING'
        check (dlq_status in ('PENDING', 'PUBLISHED', 'FAILED')),
    dlq_last_error varchar(500)
);

create index outbox_dead_letters_pending_idx
    on outbox_dead_letters (dlq_available_at)
    where dlq_published_at is null and dlq_status = 'PENDING';
