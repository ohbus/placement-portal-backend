create or replace function reject_audit_record_mutation()
returns trigger
language plpgsql
as $$
begin
    raise exception 'audit_records is append-only'
        using errcode = '55000';
end;
$$;

create trigger audit_records_append_only_trigger
before update or delete on audit_records
for each row
execute function reject_audit_record_mutation();

create trigger audit_records_append_only_truncate_trigger
before truncate on audit_records
execute function reject_audit_record_mutation();
