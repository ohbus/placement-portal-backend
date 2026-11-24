create table authorization_projection_watermarks (
    consumer varchar(200) not null,
    stream varchar(64) not null,
    last_event_id uuid not null,
    updated_at timestamptz not null,
    primary key (consumer, stream)
);
