-- Admissions owns the receipt ledger so replayed Kafka deliveries are harmless.
create table document_reference_events (
    event_id uuid primary key,
    document_id uuid not null,
    institution_id uuid not null,
    received_at timestamptz not null
);

create index document_reference_events_document_idx
    on document_reference_events (document_id, received_at);
