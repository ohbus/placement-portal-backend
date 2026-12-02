alter table academic_outbox add column if not exists attempts integer not null default 0;
alter table academic_outbox add column if not exists max_attempts integer not null default 3;
alter table academic_outbox add column if not exists available_at timestamptz not null default now();
alter table academic_outbox add column if not exists retry_status varchar(24) not null default 'PENDING';
alter table academic_outbox add column if not exists last_error varchar(500);

alter table offerings add column if not exists curriculum_id uuid references curricula(curriculum_id);

create table if not exists academic_inbox (
    event_id uuid primary key,
    institution_id uuid not null,
    event_type varchar(120) not null,
    payload jsonb not null,
    status varchar(24) not null default 'PENDING',
    attempts integer not null default 0,
    max_attempts integer not null default 3,
    available_at timestamptz not null default now(),
    claimed_at timestamptz,
    last_error varchar(500),
    processed_at timestamptz,
    created_at timestamptz not null default now()
);

create index if not exists idx_academic_outbox_delivery
    on academic_outbox(retry_status, available_at, created_at);
create index if not exists idx_academic_inbox_delivery
    on academic_inbox(status, available_at, created_at);
