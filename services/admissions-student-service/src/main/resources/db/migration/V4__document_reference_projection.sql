alter table document_references add column applicant_reference_hash char(64);

create index document_references_scope_scan_idx
    on document_references (institution_id, scan_status, expires_at);
