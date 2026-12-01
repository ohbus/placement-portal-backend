create table if not exists assessment_schemes (
    scheme_id uuid primary key,
    institution_id uuid not null,
    name varchar(200) not null,
    pass_mark numeric(8,2) not null,
    max_mark numeric(8,2) not null,
    state varchar(32) not null,
    created_at timestamptz not null
);

create table if not exists examinations (
    examination_id uuid primary key,
    institution_id uuid not null,
    scheme_id uuid not null references assessment_schemes(scheme_id),
    course_id uuid not null,
    term_id uuid not null,
    starts_at timestamptz not null,
    state varchar(32) not null,
    created_at timestamptz not null
);

create table if not exists marks (
    mark_id uuid primary key,
    institution_id uuid not null,
    examination_id uuid not null references examinations(examination_id),
    student_id uuid not null,
    mark numeric(8,2) not null,
    state varchar(32) not null,
    created_at timestamptz not null
);

create table if not exists result_versions (
    result_id uuid primary key,
    institution_id uuid not null,
    examination_id uuid not null,
    student_id uuid not null,
    mark numeric(8,2) not null,
    grade varchar(2) not null,
    sgpa numeric(5,2) not null,
    cgpa numeric(5,2) not null,
    version integer not null,
    state varchar(32) not null,
    previous_result_id uuid references result_versions(result_id),
    published_at timestamptz not null
);

create unique index if not exists result_versions_scope_version
    on result_versions(institution_id, examination_id, student_id, version);

create table if not exists transcript_documents (
    transcript_id uuid primary key,
    institution_id uuid not null,
    student_id uuid not null,
    result_version_id uuid not null references result_versions(result_id),
    document_reference varchar(500) not null,
    expires_at timestamptz not null,
    created_at timestamptz not null
);

create table if not exists assessment_idempotency (
    operation varchar(100) not null,
    institution_id uuid not null,
    idempotency_key varchar(128) not null,
    intent_hash varchar(128) not null,
    result_id uuid,
    created_at timestamptz not null,
    primary key (operation, institution_id, idempotency_key)
);

create table if not exists assessment_audit (
    audit_id bigserial primary key,
    institution_id uuid not null,
    target_id uuid not null,
    operation varchar(100) not null,
    actor_subject varchar(200) not null,
    reason varchar(500) not null,
    created_at timestamptz not null
);

create table if not exists assessment_outbox (
    event_id uuid primary key,
    institution_id uuid not null,
    aggregate_id uuid not null,
    event_type varchar(100) not null,
    payload jsonb not null,
    created_at timestamptz not null,
    published boolean not null default false
);

create index if not exists assessment_outbox_pending
    on assessment_outbox(created_at) where published = false;
