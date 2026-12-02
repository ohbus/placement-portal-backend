create table replay_commands (
    scope text not null,
    idempotency_key varchar(128) not null,
    institution_id uuid,
    actor_issuer varchar(500) not null,
    actor_subject varchar(500) not null,
    dlq_record_id uuid not null,
    command_id uuid primary key,
    correlation_id uuid not null,
    recorded_at timestamptz not null default now(),
    constraint replay_command_scope check (
        (scope = 'GLOBAL_PROVIDER' and institution_id is null)
        or (scope = 'INSTITUTION' and institution_id is not null)
    ),
    constraint replay_command_namespace unique nulls not distinct (scope, idempotency_key, institution_id)
);
