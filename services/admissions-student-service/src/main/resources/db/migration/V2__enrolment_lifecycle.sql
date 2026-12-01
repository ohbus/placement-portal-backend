create table students (
    student_id uuid primary key,
    institution_id uuid not null,
    source_application_id uuid not null unique references applications(application_id),
    created_at timestamptz not null,
    updated_at timestamptz not null
);

create table application_student_links (
    linkage_id uuid primary key,
    application_id uuid not null unique references applications(application_id),
    student_id uuid not null unique references students(student_id),
    institution_id uuid not null,
    linked_at timestamptz not null
);

create table enrolments (
    enrolment_id uuid primary key,
    application_id uuid not null unique references applications(application_id),
    student_id uuid not null unique references students(student_id),
    linkage_id uuid not null unique references application_student_links(linkage_id),
    institution_id uuid not null,
    operating_institution_id uuid not null,
    awarding_institution_id uuid not null,
    status varchar(16) not null check (status = 'ENROLLED'),
    actor_subject varchar(500) not null,
    enrolled_at timestamptz not null
);

create index enrolments_scope_idx on enrolments (institution_id, enrolled_at desc);
