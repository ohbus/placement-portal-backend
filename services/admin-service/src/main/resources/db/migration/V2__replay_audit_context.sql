alter table replay_commands
    add column reason varchar(500) not null default 'legacy-replay',
    add column traceparent varchar(100),
    add constraint replay_commands_traceparent_format
        check (traceparent is null or traceparent ~ '^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$');
