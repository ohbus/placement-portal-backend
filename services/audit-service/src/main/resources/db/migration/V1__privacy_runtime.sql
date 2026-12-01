create table if not exists privacy_requests (
    request_id uuid primary key,
    operation varchar(80) not null,
    principal_scope varchar(40) not null,
    institution_id uuid not null,
    idempotency_key varchar(128) not null,
    intent_hash varchar(128) not null,
    type varchar(40) not null,
    verification_id uuid not null,
    subject_ref varchar(128) not null,
    verification varchar(40) not null,
    status varchar(40) not null,
    created_at timestamptz not null,
    completed_at timestamptz,
    unique (operation, principal_scope, institution_id, idempotency_key)
);

create table if not exists privacy_verifications (
    verification_id uuid primary key,
    institution_id uuid not null,
    issuer varchar(500) not null,
    subject_ref varchar(128) not null,
    challenge_id uuid not null,
    status varchar(16) not null,
    expires_at timestamptz not null,
    created_at timestamptz not null,
    unique (institution_id, issuer, subject_ref, challenge_id)
);

create table if not exists privacy_idempotency (
    operation varchar(120) not null,
    principal_scope varchar(40) not null,
    institution_id uuid not null,
    idempotency_key varchar(128) not null,
    intent_hash varchar(128) not null,
    response_id uuid not null,
    created_at timestamptz not null,
    primary key (operation, principal_scope, institution_id, idempotency_key)
);

create index if not exists privacy_requests_institution_idx on privacy_requests (institution_id, created_at);

create table if not exists privacy_artifacts (
    artifact_id uuid primary key,
    request_id uuid not null references privacy_requests(request_id),
    institution_id uuid not null,
    format varchar(8) not null,
    expires_at timestamptz not null,
    download_capability varchar(128) not null unique,
    downloaded_at timestamptz
);

create table if not exists privacy_holds (
    hold_id uuid primary key,
    institution_id uuid not null,
    subject_ref varchar(128) not null,
    reason varchar(500) not null,
    status varchar(16) not null,
    applied_by varchar(256) not null,
    applied_at timestamptz not null,
    released_at timestamptz,
    unique (institution_id, subject_ref, status)
);

create table if not exists privacy_policies (
    policy_id varchar(128) not null,
    institution_id uuid not null,
    purpose varchar(200) not null,
    legal_basis varchar(200) not null,
    notice_version varchar(100) not null,
    retention_class varchar(100) not null,
    consent_required boolean not null,
    active boolean not null,
    recorded_at timestamptz not null,
    primary key (institution_id, policy_id)
);

create table if not exists privacy_consents (
    consent_id uuid primary key,
    institution_id uuid not null,
    subject_ref varchar(128) not null,
    purpose varchar(200) not null,
    status varchar(16) not null,
    effective_at timestamptz not null
);

create table if not exists privacy_tombstones (
    tombstone_id uuid primary key,
    institution_id uuid not null,
    subject_ref_hash varchar(128) not null,
    request_id uuid not null,
    created_at timestamptz not null
);

create table if not exists privacy_audit (
    audit_id uuid primary key,
    action varchar(120) not null,
    institution_id uuid not null,
    subject_ref_hash varchar(128),
    actor_issuer varchar(500) not null,
    actor_subject_hash varchar(128) not null,
    outcome varchar(32) not null,
    reason_hash varchar(128),
    correlation_id uuid,
    occurred_at timestamptz not null
);

create index if not exists privacy_audit_institution_idx on privacy_audit (institution_id, occurred_at);

create or replace function privacy_append_only_guard() returns trigger
language plpgsql as $$
begin
    raise exception 'privacy append-only record cannot be changed';
end;
$$;

drop trigger if exists privacy_audit_append_only on privacy_audit;
create trigger privacy_audit_append_only
before update or delete on privacy_audit
for each row execute function privacy_append_only_guard();

drop trigger if exists privacy_tombstone_append_only on privacy_tombstones;
create trigger privacy_tombstone_append_only
before update or delete on privacy_tombstones
for each row execute function privacy_append_only_guard();
