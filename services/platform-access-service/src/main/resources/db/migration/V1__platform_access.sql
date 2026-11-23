create table institutions (
    institution_id uuid primary key,
    name varchar(200) not null,
    type varchar(32) not null check (type in ('UNIVERSITY', 'COLLEGE', 'CAMPUS')),
    awarding_institution_id uuid references institutions(institution_id),
    active boolean not null default true,
    created_at timestamptz not null,
    updated_at timestamptz not null,
    check (awarding_institution_id is null or awarding_institution_id <> institution_id)
);

create table campuses (
    campus_id uuid primary key,
    institution_id uuid not null references institutions(institution_id),
    name varchar(200) not null,
    active boolean not null default true,
    created_at timestamptz not null,
    unique (institution_id, name)
);

create table departments (
    department_id uuid primary key,
    institution_id uuid not null references institutions(institution_id),
    campus_id uuid references campuses(campus_id),
    name varchar(200) not null,
    active boolean not null default true,
    created_at timestamptz not null,
    unique (institution_id, name)
);

create table principals (
    principal_id uuid primary key,
    issuer varchar(500) not null,
    subject varchar(500) not null,
    created_at timestamptz not null,
    unique (issuer, subject)
);

create table roles (
    role_id uuid primary key,
    name varchar(100) not null unique,
    active boolean not null default true
);

create table permissions (
    permission_id uuid primary key,
    capability varchar(200) not null unique,
    active boolean not null default true
);

create table role_permissions (
    role_id uuid not null references roles(role_id),
    permission_id uuid not null references permissions(permission_id),
    primary key (role_id, permission_id)
);

create table memberships (
    membership_id uuid primary key,
    principal_id uuid not null references principals(principal_id),
    institution_id uuid not null references institutions(institution_id),
    role_id uuid not null references roles(role_id),
    active boolean not null default true,
    created_at timestamptz not null,
    unique (principal_id, institution_id, role_id)
);

create table idempotency_records (
    idempotency_key varchar(128) primary key,
    intent_hash char(64) not null,
    result_json jsonb not null,
    created_at timestamptz not null
);

create table outbox_events (
    event_id uuid primary key,
    topic varchar(250) not null,
    event_key varchar(250) not null,
    payload jsonb not null,
    attempts integer not null default 0,
    available_at timestamptz not null,
    published_at timestamptz,
    last_error varchar(500)
);

create index outbox_events_available_idx on outbox_events (available_at) where published_at is null;

create table inbox_events (
    event_id uuid not null,
    consumer varchar(200) not null,
    processed_at timestamptz not null,
    primary key (event_id, consumer)
);

create table audit_records (
    audit_id uuid primary key,
    actor_id varchar(500) not null,
    action varchar(200) not null,
    target_id uuid,
    outcome varchar(32) not null check (outcome in ('SUCCESS', 'DENIED')),
    reason varchar(500),
    correlation_id uuid not null,
    traceparent varchar(100),
    created_at timestamptz not null
);

create index audit_records_search_idx on audit_records (actor_id, action, created_at desc);

insert into roles(role_id, name) values
    ('00000000-0000-0000-0000-000000000001', 'platform-super-admin'),
    ('00000000-0000-0000-0000-000000000002', 'institution-operator'),
    ('00000000-0000-0000-0000-000000000003', 'faculty'),
    ('00000000-0000-0000-0000-000000000004', 'student')
on conflict (name) do nothing;

insert into permissions(permission_id, capability) values
    ('00000000-0000-0000-0000-000000000101', 'topology.read'),
    ('00000000-0000-0000-0000-000000000102', 'topology.mutate'),
    ('00000000-0000-0000-0000-000000000103', 'authorization.read'),
    ('00000000-0000-0000-0000-000000000104', 'authorization.mutate')
on conflict (capability) do nothing;

insert into role_permissions(role_id, permission_id)
select r.role_id, p.permission_id
from roles r cross join permissions p
where (r.name = 'platform-super-admin' and p.capability in ('topology.read', 'topology.mutate', 'authorization.read', 'authorization.mutate'))
   or (r.name = 'institution-operator' and p.capability = 'topology.read')
on conflict do nothing;
