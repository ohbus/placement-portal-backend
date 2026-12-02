create table finance_eligibility_commands (
    institution_id uuid not null,
    idempotency_key varchar(128) not null,
    intent_hash varchar(128) not null,
    primary key (institution_id, idempotency_key)
);
