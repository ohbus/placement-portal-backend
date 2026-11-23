# Spec Delta

## Purpose

Defines private, validated document storage and retrieval for admissions, compliance, and generated academic artifacts without leaking content through service events.

## ADDED Requirements

### Requirement: Documents are validated before availability
The system SHALL validate document type, size, checksum, ownership, and malware status before making an uploaded or generated document available to authorized readers.

#### Scenario: Accept a clean upload
- **WHEN** an authorized user uploads an allowed document with a valid checksum and clean scan
- **THEN** metadata is stored with institution scope and the document becomes available through authorized access

#### Scenario: Quarantine malware
- **WHEN** ClamAV or validation identifies a disallowed document
- **THEN** the document is quarantined, unavailable for download, and the reason is auditable without publishing content

### Requirement: Downloads are private and expiring
The system SHALL require current authorization for every download and SHALL issue only short-lived, scoped download access that cannot be used outside the owning institution or approved global scope.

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

### Requirement: Document activity is auditable and compatible
The system SHALL audit upload, scan, quarantine, generation, download, and export events, emit document and failure metrics with W3C traces, and keep document contents out of Kafka and logs while versioning metadata contracts compatibly.

#### Scenario: Audit generated transcript
- **WHEN** a transcript is generated and downloaded
- **THEN** the audit trail records document ID, actor, institution, reason where required, correlation ID, and outcome without storing document bytes
