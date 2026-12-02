alter table finance_audit add column correlation_id uuid;
alter table finance_audit add column traceparent varchar(55);
alter table finance_outbox add column correlation_id uuid;
alter table finance_outbox add column traceparent varchar(55);

alter table finance_audit add constraint finance_audit_traceparent_format
    check (traceparent is null or traceparent ~ '^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$');
alter table finance_outbox add constraint finance_outbox_traceparent_format
    check (traceparent is null or traceparent ~ '^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$');
