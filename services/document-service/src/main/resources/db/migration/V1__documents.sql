create table documents (
    document_id uuid primary key,
    institution_id uuid not null,
    owner_reference varchar(128) not null,
    filename varchar(255) not null,
    content_type varchar(128) not null,
    checksum_sha256 char(64) not null,
    object_key varchar(512) not null unique,
    state varchar(32) not null check (state in ('PENDING_SCAN', 'AVAILABLE', 'QUARANTINED', 'FAILED')),
    idempotency_key varchar(128) not null,
    intent_hash char(64) not null,
    scan_detail varchar(64),
    created_at timestamptz not null,
    updated_at timestamptz not null,
    unique (institution_id, idempotency_key)
);

create index documents_institution_state_idx on documents (institution_id, state, created_at);

create table document_audit (
    audit_id bigserial primary key,
    document_id uuid not null references documents(document_id),
    institution_id uuid not null,
    action varchar(64) not null,
    outcome varchar(32) not null,
    created_at timestamptz not null
);

create table document_outbox (
    event_id uuid primary key,
    document_id uuid not null references documents(document_id),
    institution_id uuid not null,
    event_type varchar(128) not null,
    payload jsonb not null,
    created_at timestamptz not null,
    published_at timestamptz
);
