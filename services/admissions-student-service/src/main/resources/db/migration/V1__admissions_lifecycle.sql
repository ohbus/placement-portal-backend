create table admission_cycles (
    cycle_id uuid primary key,
    institution_id uuid not null,
    name varchar(200) not null,
    opens_at timestamptz not null,
    closes_at timestamptz not null,
    status varchar(16) not null check (status in ('DRAFT', 'OPEN', 'CLOSED')),
    created_at timestamptz not null,
    updated_at timestamptz not null,
    check (opens_at < closes_at)
);

create table applications (
    application_id uuid primary key,
    institution_id uuid not null,
    cycle_id uuid not null references admission_cycles(cycle_id),
    programme_id uuid not null,
    applicant_reference varchar(128) not null,
    state varchar(32) not null check (state in ('DRAFT', 'SUBMITTED', 'UNDER_REVIEW', 'NEEDS_INFORMATION', 'WAITLISTED', 'OFFERED', 'REJECTED', 'ACCEPTED', 'WITHDRAWN')),
    requested_items jsonb not null default '[]'::jsonb,
    created_at timestamptz not null,
    updated_at timestamptz not null
);

create table application_transitions (
    transition_id uuid primary key,
    application_id uuid not null references applications(application_id),
    from_state varchar(32) not null,
    to_state varchar(32) not null,
    action varchar(40) not null,
    actor_subject varchar(500) not null,
    reason varchar(500),
    created_at timestamptz not null
);

create table application_verification_decisions (
    decision_id uuid primary key,
    application_id uuid not null references applications(application_id),
    institution_id uuid not null,
    decision varchar(32) not null check (decision in ('VERIFIED')),
    result varchar(64) not null,
    actor_subject varchar(500) not null,
    reason varchar(500) not null,
    created_at timestamptz not null
);

-- Local projection owned by admissions; document-service remains the source of document bytes.
create table document_references (
    document_id uuid primary key,
    institution_id uuid not null,
    applicant_reference varchar(128) not null,
    scan_status varchar(32) not null check (scan_status in ('CLEAN', 'QUARANTINED', 'PENDING')),
    expires_at timestamptz not null
);

create table application_documents (
    application_id uuid not null references applications(application_id),
    document_id uuid not null references document_references(document_id),
    institution_id uuid not null,
    linked_at timestamptz not null,
    primary key (application_id, document_id)
);

create table idempotency_records (
    operation varchar(100) not null,
    institution_id uuid not null,
    idempotency_key varchar(128) not null,
    intent_hash char(64) not null,
    result_json jsonb not null,
    created_at timestamptz not null,
    primary key (operation, institution_id, idempotency_key)
);

create table outbox_events (
    event_id uuid primary key,
    topic varchar(250) not null,
    event_key varchar(250) not null,
    payload jsonb not null,
    attempts integer not null default 0,
    available_at timestamptz not null,
    published_at timestamptz,
    correlation_id uuid,
    traceparent varchar(100)
);

create table audit_records (
    audit_id uuid primary key,
    actor_subject varchar(500) not null,
    action varchar(200) not null,
    target_id uuid,
    institution_id uuid not null,
    outcome varchar(32) not null check (outcome in ('SUCCESS', 'DENIED')),
    reason varchar(500),
    correlation_id uuid not null,
    created_at timestamptz not null
);

create index applications_scope_idx on applications (institution_id, updated_at desc);
create index application_transitions_app_idx on application_transitions (application_id, created_at);
