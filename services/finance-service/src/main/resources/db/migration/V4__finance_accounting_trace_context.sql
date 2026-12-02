alter table finance_accounting_projection add column correlation_id uuid;
alter table finance_accounting_projection add column traceparent varchar(55);

alter table finance_accounting_projection add constraint finance_accounting_traceparent_format
    check (traceparent is null or traceparent ~ '^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$');
