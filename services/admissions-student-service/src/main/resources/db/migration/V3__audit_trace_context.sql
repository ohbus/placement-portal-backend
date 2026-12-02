alter table audit_records add column if not exists traceparent varchar(100);

alter table audit_records add constraint audit_records_traceparent_format
    check (traceparent is null or traceparent ~ '^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$');
