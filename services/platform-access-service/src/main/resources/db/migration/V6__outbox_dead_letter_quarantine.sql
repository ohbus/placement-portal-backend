alter table outbox_dead_letters
    alter column correlation_id drop not null;

alter table outbox_dead_letters
    add column if not exists quarantine_reason varchar(64) not null default 'NONE'
        check (quarantine_reason in ('NONE', 'MISSING_CORRELATION_ID'));
