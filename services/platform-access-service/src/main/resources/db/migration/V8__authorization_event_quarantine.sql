create table authorization_event_quarantine (
    quarantine_id uuid primary key,
    event_id uuid,
    consumer varchar(200) not null,
    topic varchar(250) not null,
    raw_payload text not null,
    payload_digest char(64) not null
        check (payload_digest ~ '^[0-9a-f]{64}$'),
    error_code varchar(80) not null,
    error_name varchar(200) not null,
    attempts integer not null default 0
        check (attempts >= 0),
    max_attempts integer not null default 5
        check (max_attempts > 0),
    retry_status varchar(32) not null default 'RETRY_PENDING'
        check (retry_status in (
            'RETRY_PENDING',
            'DEAD_LETTERED',
            'REPLAY_PENDING',
            'REPLAYED',
            'REPLAY_FAILED'
        )),
    next_retry_at timestamptz,
    dead_lettered_at timestamptz,
    replay_actor varchar(500),
    replay_reason varchar(500),
    replay_requested_at timestamptz,
    replayed_at timestamptz,
    correlation_id uuid,
    traceparent varchar(100),
    created_at timestamptz not null,
    updated_at timestamptz not null,
    check (attempts <= max_attempts),
    check (traceparent is null or traceparent ~ '^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$'),
    unique (consumer, topic, payload_digest)
);

create index authorization_event_quarantine_due_idx
    on authorization_event_quarantine (next_retry_at)
    where retry_status = 'RETRY_PENDING' and next_retry_at is not null;

create index authorization_event_quarantine_replay_idx
    on authorization_event_quarantine (retry_status, replay_requested_at)
    where retry_status in ('REPLAY_PENDING', 'REPLAY_FAILED');
