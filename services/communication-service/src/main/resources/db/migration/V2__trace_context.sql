alter table notices add column traceparent varchar(55);
alter table notice_audit add column traceparent varchar(55);

alter table notices add constraint notices_traceparent_format_ck
    check (traceparent is null or traceparent ~ '^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$');
alter table notice_audit add constraint notice_audit_traceparent_format_ck
    check (traceparent is null or traceparent ~ '^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$');
