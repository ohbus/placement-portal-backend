create table if not exists fee_structures (
    fee_structure_id uuid primary key,
    institution_id uuid not null,
    academic_term_id uuid not null,
    name varchar(128) not null,
    amount numeric(18,2) not null check (amount > 0),
    idempotency_key varchar(128) not null,
    intent_hash varchar(128) not null,
    created_at timestamptz not null,
    unique (institution_id, idempotency_key)
);
create table if not exists demands (
    demand_id uuid primary key,
    institution_id uuid not null,
    student_id uuid not null,
    academic_term_id uuid not null,
    amount numeric(18,2) not null check (amount > 0),
    concession numeric(18,2) not null check (concession >= 0 and concession <= amount),
    outstanding numeric(18,2) not null check (outstanding >= 0),
    due_date date not null,
    status varchar(32) not null,
    idempotency_key varchar(128) not null,
    intent_hash varchar(128) not null,
    created_at timestamptz not null,
    updated_at timestamptz not null,
    unique (institution_id, idempotency_key)
);
create table if not exists instalments (
    instalment_id uuid primary key,
    institution_id uuid not null,
    demand_id uuid not null references demands(demand_id),
    amount numeric(18,2) not null check (amount > 0),
    due_date date not null,
    status varchar(32) not null,
    idempotency_key varchar(128) not null,
    intent_hash varchar(128) not null,
    created_at timestamptz not null,
    unique (institution_id, idempotency_key)
);
create table if not exists payments (
    payment_id uuid primary key,
    institution_id uuid not null,
    demand_id uuid not null references demands(demand_id),
    amount numeric(18,2) not null check (amount > 0),
    provider_reference varchar(256) not null,
    status varchar(32) not null,
    idempotency_key varchar(128) not null,
    intent_hash varchar(128) not null,
    created_at timestamptz not null,
    updated_at timestamptz not null,
    unique (institution_id, idempotency_key),
    unique (institution_id, provider_reference)
);
create table if not exists receipts (
    receipt_id uuid primary key,
    payment_id uuid not null unique references payments(payment_id),
    institution_id uuid not null,
    demand_id uuid not null references demands(demand_id),
    amount numeric(18,2) not null,
    created_at timestamptz not null
);
create table if not exists payment_quarantine (
    quarantine_id uuid primary key,
    institution_id uuid not null,
    demand_id uuid not null,
    provider_reference varchar(256) not null,
    amount numeric(18,2) not null,
    created_at timestamptz not null
);
create table if not exists finance_audit (
    audit_id uuid primary key,
    institution_id uuid not null,
    demand_id uuid,
    action varchar(64) not null,
    outcome varchar(32) not null,
    created_at timestamptz not null
);
