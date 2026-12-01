alter table fee_structures add column active boolean not null default true;
alter table demands add column fee_structure_id uuid references fee_structures(fee_structure_id);
create table finance_student_eligibility (
 institution_id uuid not null,
 academic_term_id uuid not null,
 student_id uuid not null,
 eligible boolean not null,
 valid_until timestamptz not null,
 primary key (institution_id,academic_term_id,student_id)
);
create table finance_callbacks (
 institution_id uuid not null,
 idempotency_key varchar(128) not null,
 intent_hash varchar(128) not null,
 payment_id uuid not null references payments(payment_id),
 primary key (institution_id,idempotency_key)
);
alter table finance_audit add column actor_id varchar(256);
alter table finance_audit add column reason varchar(1024);
create unique index payment_quarantine_conflict on payment_quarantine(institution_id,demand_id,provider_reference,amount);
create table finance_outbox (
 event_id uuid primary key,
 institution_id uuid not null,
 demand_id uuid,
 action varchar(64) not null,
 status varchar(16) not null default 'PENDING' check (status in ('PENDING','DELIVERED','DLQ')),
 attempts integer not null default 0,
 available_at timestamptz not null default now(),
 created_at timestamptz not null default now()
);
create index finance_outbox_pending on finance_outbox(status,available_at);
create table finance_accounting_projection (
 event_id uuid primary key,
 institution_id uuid not null,
 demand_id uuid,
 action varchar(64) not null,
 projected_at timestamptz not null default now()
);

create table finance_command_keys (
 institution_id uuid not null,
 idempotency_key varchar(128) not null,
 intent_hash varchar(128) not null,
 payment_id uuid not null references payments(payment_id),
 primary key (institution_id,idempotency_key)
);
insert into finance_command_keys select institution_id,idempotency_key,intent_hash,payment_id from payments;
