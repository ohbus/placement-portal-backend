# Spec Delta

## Purpose

Defines private, validated document storage and retrieval for admissions, compliance, and generated academic artifacts without leaking content through service events.

## ADDED Requirements

### Requirement: Documents are validated before availability
The system SHALL store document bytes only in private MinIO storage and SHALL
validate document type, size, checksum, ownership, and a successful ClamAV scan
before making an uploaded or generated document available to authorized readers.

#### Scenario: Accept a clean upload
- **WHEN** an authorized user uploads an allowed document with a valid checksum and clean scan
- **THEN** metadata is stored with institution scope and the document becomes available through authorized access

#### Scenario: Quarantine malware
- **WHEN** ClamAV or validation identifies a disallowed document
- **THEN** the document is quarantined, unavailable for download, and the reason is auditable without publishing content

#### Scenario: Scanner unavailable
- **WHEN** ClamAV is unavailable or returns an invalid or ambiguous result
- **THEN** the document remains unavailable and quarantined or pending, retry is bounded, and the system does not treat the document as clean

### Requirement: Downloads are private and expiring
The system SHALL require current authorization for every download and SHALL
issue only expiry-bound, short-lived, scoped download access that cannot be
used outside the owning institution or approved global scope.

#### Scenario: Authorized download
- **WHEN** an authorized user requests a clean document
- **THEN** the system returns an expiring download capability and audits the access

#### Scenario: Deny cross-tenant download
- **WHEN** a user requests another institution's document or an expired capability
- **THEN** the system denies access without revealing content or storage location

### Requirement: Document commands are idempotent and recoverable
The system SHALL deduplicate uploads and generation requests by idempotency key and checksum or source version, and SHALL retry scanning and generation without creating duplicate business documents.

#### Scenario: Duplicate upload
- **WHEN** the same clean content is uploaded twice with the same idempotency key
- **THEN** the original document reference is returned and only one available document exists

#### Scenario: Storage failure
- **WHEN** object storage is unavailable during a document transaction
- **THEN** the business record remains pending or rolls back atomically according to its state, retries are bounded, and no broken download is issued

#### Scenario: Checksum mismatch
- **WHEN** uploaded bytes do not match the declared checksum
- **THEN** no available document is created, the bytes are not exposed, and the rejected outcome is audited with safe metadata

### Requirement: Document activity is auditable and compatible
The system SHALL audit upload, scan, quarantine, generation, download, and export events, emit document and failure metrics with W3C traces, and keep document contents out of Kafka and logs while versioning metadata contracts compatibly.

#### Scenario: Audit generated transcript
- **WHEN** a transcript is generated and downloaded
- **THEN** the audit trail records document ID, actor, institution, reason where required, correlation ID, and outcome without storing document bytes

#### Scenario: Audit upload and scan outcomes
- **WHEN** an upload is accepted and scanning completes or remains unavailable
- **THEN** the document audit records the upload and scan outcomes with safe metadata only, while the document remains unavailable unless the scan is `CLEAN`
