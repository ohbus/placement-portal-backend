alter table inbox_events
    alter column processed_at drop not null,
    add column if not exists topic varchar(250),
    add column if not exists payload jsonb,
    add column if not exists max_attempts integer not null default 5
        check (max_attempts > 0),
    add column if not exists next_retry_at timestamptz,
    add column if not exists replay_eligible boolean not null default false,
    add column if not exists dead_lettered_at timestamptz,
    add column if not exists processing_started_at timestamptz;

alter table inbox_events
    add constraint inbox_events_attempts_bounds
        check (attempts >= 0 and attempts <= max_attempts),
    add constraint inbox_events_retry_status_values
        check (retry_status in ('PROCESSED', 'PROCESSING', 'RETRY_PENDING', 'DEAD_LETTERED'));

create index if not exists inbox_events_retry_dead_letter_idx
    on inbox_events (next_retry_at)
    where dead_lettered_at is null;
