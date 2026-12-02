create table if not exists generated_document_references (
    event_id uuid primary key,
    institution_id uuid not null,
    transcript_id uuid not null,
    student_id uuid not null,
    source_reference varchar(500) not null,
    result_version_id uuid not null,
    correlation_id uuid not null,
    traceparent varchar(255),
    created_at timestamptz not null default now()
);

create unique index if not exists generated_document_reference_unique
    on generated_document_references (institution_id, student_id, result_version_id);
