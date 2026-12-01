alter table idempotency_records
    add column operation varchar(200),
    add column scope_type varchar(32),
    add column scope_institution_id uuid references institutions(institution_id);

update idempotency_records
set operation = 'legacy',
    scope_type = 'LEGACY'
where operation is null
   or scope_type is null;

alter table idempotency_records
    alter column operation set not null,
    alter column scope_type set not null,
    drop constraint idempotency_records_pkey;

alter table idempotency_records
    add constraint idempotency_records_scope_ck check (
        (scope_type = 'GLOBAL_PROVIDER' and scope_institution_id is null)
        or (scope_type = 'INSTITUTION' and scope_institution_id is not null)
        or scope_type = 'LEGACY'
    );

create unique index idempotency_records_namespace_uq
    on idempotency_records (
        operation,
        scope_type,
        coalesce(scope_institution_id, '00000000-0000-0000-0000-000000000000'::uuid),
        idempotency_key
    );
