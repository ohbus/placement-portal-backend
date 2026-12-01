create table if not exists academic_years (
    year_id uuid primary key,
    institution_id uuid not null,
    name varchar(120) not null,
    starts_on date not null,
    ends_on date not null,
    state varchar(24) not null,
    unique (institution_id, name),
    check (starts_on < ends_on)
);

create table if not exists terms (
    term_id uuid primary key,
    institution_id uuid not null,
    year_id uuid not null references academic_years(year_id),
    name varchar(120) not null,
    starts_on date not null,
    ends_on date not null,
    state varchar(24) not null,
    unique (institution_id, year_id, name),
    check (starts_on < ends_on)
);

create table if not exists programmes (
    programme_id uuid primary key,
    institution_id uuid not null,
    code varchar(40) not null,
    name varchar(200) not null,
    state varchar(24) not null,
    unique (institution_id, code)
);

create table if not exists curricula (
    curriculum_id uuid primary key,
    institution_id uuid not null,
    programme_id uuid not null references programmes(programme_id),
    version varchar(40) not null,
    active boolean not null,
    unique (institution_id, programme_id, version)
);

create table if not exists courses (
    course_id uuid primary key,
    institution_id uuid not null,
    code varchar(40) not null,
    name varchar(200) not null,
    credits numeric(5,2) not null check (credits > 0),
    prerequisites jsonb not null default '[]'::jsonb,
    state varchar(24) not null,
    unique (institution_id, code)
);

create table if not exists offerings (
    offering_id uuid primary key,
    institution_id uuid not null,
    term_id uuid not null references terms(term_id),
    course_id uuid not null references courses(course_id),
    section varchar(40) not null,
    capacity integer not null check (capacity > 0),
    faculty_subject varchar(160),
    state varchar(24) not null,
    unique (institution_id, term_id, course_id, section)
);

create table if not exists faculty_assignments (
    assignment_id uuid primary key,
    institution_id uuid not null,
    offering_id uuid not null references offerings(offering_id),
    faculty_subject varchar(160) not null,
    active boolean not null default true,
    unique (institution_id, offering_id, faculty_subject)
);

create table if not exists registrations (
    registration_id uuid primary key,
    institution_id uuid not null,
    student_id uuid not null,
    offering_id uuid not null references offerings(offering_id),
    state varchar(24) not null,
    created_at timestamptz not null,
    unique (institution_id, student_id, offering_id)
);

create table if not exists attendance_sessions (
    session_id uuid primary key,
    institution_id uuid not null,
    offering_id uuid not null references offerings(offering_id),
    session_date date not null,
    locked_at timestamptz,
    created_at timestamptz not null
);

create table if not exists attendance_marks (
    mark_id uuid primary key,
    institution_id uuid not null,
    session_id uuid not null references attendance_sessions(session_id),
    student_id uuid not null,
    status varchar(16) not null,
    version integer not null default 1,
    updated_at timestamptz not null,
    unique (institution_id, session_id, student_id)
);

create table if not exists attendance_corrections (
    correction_id uuid primary key,
    institution_id uuid not null,
    mark_id uuid not null references attendance_marks(mark_id),
    previous_status varchar(16) not null,
    corrected_status varchar(16) not null,
    reason varchar(500) not null,
    actor_subject varchar(200) not null,
    created_at timestamptz not null
);

create table if not exists academic_idempotency (
    operation varchar(80) not null,
    institution_id uuid not null,
    idempotency_key varchar(128) not null,
    intent_hash varchar(128) not null,
    result_json jsonb not null,
    created_at timestamptz not null,
    primary key (operation, institution_id, idempotency_key)
);

create table if not exists academic_audit (
    audit_id uuid primary key,
    institution_id uuid not null,
    operation varchar(80) not null,
    target_id uuid,
    outcome varchar(24) not null,
    actor_subject varchar(200) not null,
    reason varchar(500),
    correlation_id uuid not null,
    created_at timestamptz not null
);

create table if not exists academic_outbox (
    event_id uuid primary key,
    institution_id uuid not null,
    event_type varchar(120) not null,
    aggregate_id uuid not null,
    payload jsonb not null,
    published_at timestamptz,
    created_at timestamptz not null
);

create index if not exists idx_attendance_marks_student on attendance_marks(institution_id, student_id);
