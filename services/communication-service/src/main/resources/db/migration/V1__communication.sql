create table notices (
    notice_id uuid primary key,
    institution_id uuid not null,
    idempotency_key varchar(128) not null,
    fingerprint char(64) not null,
    template_name varchar(160) not null,
    template_version integer not null check (template_version > 0),
    audience varchar(160) not null,
    subject varchar(240) not null,
    body text not null,
    state varchar(16) not null check (state in ('PENDING', 'SENT', 'PARTIAL', 'FAILED', 'DLQ')),
    correlation_id uuid not null,
    actor_reference varchar(255) not null,
    created_at timestamptz not null
);

create unique index notices_institution_idempotency_uq on notices(institution_id, idempotency_key);
create index notices_institution_created_idx on notices(institution_id, created_at desc);

create table notice_recipients (
    recipient_id uuid primary key,
    notice_id uuid not null references notices(notice_id),
    institution_id uuid not null,
    subject_reference varchar(255) not null,
    channel varchar(16) not null check (channel in ('EMAIL', 'SMS')),
    destination varchar(320) not null,
    state varchar(16) not null check (state in ('PENDING', 'SENT', 'FAILED', 'DLQ', 'SUPPRESSED')),
    attempts integer not null default 0 check (attempts >= 0),
    external_reference varchar(255),
    unique(notice_id, subject_reference, channel, destination)
);

create index notice_recipients_institution_idx on notice_recipients(institution_id, notice_id);

create table delivery_attempts (
    attempt_id uuid primary key,
    notice_id uuid not null references notices(notice_id),
    recipient_id uuid not null references notice_recipients(recipient_id),
    attempt_number integer not null check (attempt_number > 0),
    state varchar(16) not null check (state in ('PENDING', 'SENT', 'FAILED', 'DLQ', 'SUPPRESSED')),
    external_reference varchar(255),
    created_at timestamptz not null
);

create index delivery_attempts_notice_recipient_idx on delivery_attempts(notice_id, recipient_id, created_at desc);

create table notice_audit (
    event_id uuid primary key,
    notice_id uuid not null references notices(notice_id),
    institution_id uuid not null,
    actor_reference varchar(255) not null,
    action varchar(64) not null,
    outcome varchar(32) not null,
    reason varchar(500) not null,
    correlation_id uuid not null,
    occurred_at timestamptz not null,
    previous_integrity_hash char(64) not null,
    integrity_hash char(64) not null
);

create index notice_audit_institution_time_idx on notice_audit(institution_id, occurred_at desc);

create or replace function deny_notice_audit_mutation() returns trigger language plpgsql as $$
begin
    raise exception 'notice audit is append-only';
end;
$$;

create trigger notice_audit_append_only before update or delete on notice_audit
    for each row execute function deny_notice_audit_mutation();
