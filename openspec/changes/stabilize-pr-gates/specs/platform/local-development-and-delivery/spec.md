# platform/local-development-and-delivery Specification

## ADDED Requirements

### Requirement: Native capability declarations are validated fail closed

The delivery verifier SHALL require exactly one active
`implementation("org.graalvm.buildtools:native-gradle-plugin:1.1.20")`
declaration. It SHALL ignore declarations inside line comments, nested block
comments, and string literals. Missing, unsupported, malformed, duplicate, or
conflicting active declarations SHALL fail verification.

#### Scenario: Accept one active pinned declaration

- **WHEN** the build logic contains exactly one active implementation
  declaration for `org.graalvm.buildtools:native-gradle-plugin:1.1.20`
- **THEN** the native capability verifier succeeds

#### Scenario: Ignore comments and strings

- **WHEN** a pinned or unsupported declaration appears only inside a line
  comment, a nested block comment, or a string literal, and the build logic
  contains exactly one active pinned declaration
- **THEN** the verifier evaluates only the active declaration and succeeds

#### Scenario: Reject invalid or ambiguous declarations

- **WHEN** the active declarations are missing, malformed, unsupported,
  duplicated, or contain conflicting native plugin versions
- **THEN** the verifier exits unsuccessfully with an actionable diagnostic and
  never reports the capability as present
## MODIFIED Requirements

### Requirement: GHCR publishes exclusively attested multi-arch Native Distroless images for application services

GHCR publication at ghcr.io/ohbus/placement-portal-<service> SHALL be restricted exclusively to attested multi-arch linux/amd64 and linux/arm64 Native Distroless OCI images for the 11 application services, pushing immutable sha-<short> and rolling qa tags only on master pushes while keeping pull requests read-only.

#### Scenario: Master push publishes attested multi-arch Native Distroless images for all 11 services

- **WHEN** `ci-branch.yml` executes on a push to `master` with `fetch-depth: 0`
- **THEN** it builds `linux/amd64` on `ubuntu-24.04` and `linux/arm64` on `ubuntu-24.04-arm` across the 22 native matrix legs, pushes each tagged native image and captures its registry manifest digest and uploads a per-leg digest artifact (`ghcr-digest-<service>-<arch>`), assembles the multi-arch OCI index from the 22 downloaded per-leg digest artifacts with `docker buildx imagetools create` for `gateway-service`, `platform-access-service`, `admissions-student-service`, `academics-attendance-service`, `finance-service`, `assessment-result-service`, `communication-service`, `document-service`, `audit-service`, `analytics-service`, and `admin-service` at `ghcr.io/ohbus/placement-portal-<service>`, tags the standardized 12-character `sha-<short>` (`${COMMIT_SHA:0:12}`) and `qa`, and attaches provenance and CycloneDX SBOM attestations

#### Scenario: JVM, migration, and admin-ui artifacts are never pushed to GHCR

- **WHEN** any CI or release workflow runs
- **THEN** JVM Distroless application images, database migration runner images, and `admin-ui` assets are retained only as GitHub Actions run artifacts and are never pushed to `ghcr.io`

#### Scenario: Pull request workflows remain read-only toward GHCR and deployment secrets

- **WHEN** `ci-pr.yml` executes for a same-repository or fork pull request
- **THEN** it does not authenticate to `ghcr.io`, push container manifests, or access deployment environment secrets

#### Scenario: Capture one digest from a successful native push

- **WHEN** a publishing leg tags and pushes the same GHCR reference
- **THEN** it accepts exactly one Docker summary with an optional tag prefix, `digest:`, a digest matching `^sha256:[0-9a-f]{64}$` and an optional numeric size field
- **AND** a failed push or missing, malformed or repeated digest summary fails the leg before digest upload

#### Scenario: Verify the full matrix before creating any index

- **WHEN** the publisher downloads the current run's 22 digest artifacts
- **THEN** it requires one `<service>-<arch>-digest.json` for each expected pair containing exactly `service`, `arch` and `digest` with matching identity and a valid lowercase SHA-256 digest
- **AND** any missing, ambiguous or invalid pair blocks all assembly
- **AND** each index uses only its two verified `ghcr.io/ohbus/placement-portal-<service>@sha256:<hex>` sources

#### Scenario: Bind both attestations to the saved index

- **WHEN** the publisher resolves each newly assembled commit tag and saves all 11 validated index digests in `ghcr-native-digests.json`
- **THEN** each service uses its saved digest and exactly one matching CycloneDX JSON SBOM with nonempty components from the same run to publish provenance and SBOM attestations to GHCR for the same index
- **AND** missing, invalid or ambiguous inputs or incorrect manifest service coverage fail the affected job without resolving a tag again or using another run
- **AND** QA deployment requires successful publication and both attestations for every service

### Requirement: Gradle mirror fallback preserves dependency integrity

Gradle dependency resolution SHALL try the HTTPS Google-hosted Maven Central
mirror before Maven Central when the mirror is unavailable, and SHALL verify
repository metadata and every resolved plugin/dependency artifact with the
checked-in `gradle/verification-metadata.xml` SHA-256 entries in strict mode.
The repository SHALL set `org.gradle.dependency.verification=strict` in
`gradle.properties` so CI enforces that mode explicitly.
The fallback SHALL NOT permit an unverified artifact to replace a verified one.

#### Scenario: Mirror communication failure falls back only to matching content

- **WHEN** the Google-hosted Maven Central mirror is disabled after a
  communication failure and Gradle resolves a pinned plugin or dependency from
  Maven Central
- **THEN** Gradle continues to Maven Central because the repository block opts
  into fallback
- **AND** the build fails if the artifact or its repository metadata does not
  match the checked-in SHA-256 verification metadata
