alter table assessment_audit
    add column if not exists correlation_id uuid,
    add column if not exists traceparent varchar(55);
