alter table audit_records
    add column if not exists actor_issuer varchar(500),
    add column if not exists actor_subject varchar(500),
    add column if not exists scope_type varchar(32);

update audit_records
set actor_subject = actor_id
where actor_subject is null;

update audit_records
set scope_type = 'INSTITUTION'
where scope_institution_id is not null;

alter table audit_records
    add constraint audit_records_scope_type_check
        check (scope_type is null or scope_type in ('GLOBAL_PROVIDER', 'INSTITUTION'));

alter table audit_records
    add constraint audit_records_scope_consistency_check
        check (scope_type is null
            or (scope_type = 'GLOBAL_PROVIDER' and scope_institution_id is null)
            or (scope_type = 'INSTITUTION' and scope_institution_id is not null));

create index if not exists audit_records_search_v3_idx
    on audit_records (created_at desc, audit_id desc);

create index if not exists audit_records_actor_search_idx
    on audit_records (actor_issuer, actor_subject, created_at desc, audit_id desc);
