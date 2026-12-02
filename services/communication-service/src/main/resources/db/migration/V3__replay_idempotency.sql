create table notice_replays (
    institution_id uuid not null,
    notice_id uuid not null references notices(notice_id),
    idempotency_key varchar(128) not null,
    recorded_at timestamptz not null default now(),
    primary key (institution_id, notice_id, idempotency_key)
);

create index notice_replays_institution_idx on notice_replays(institution_id, recorded_at desc);
