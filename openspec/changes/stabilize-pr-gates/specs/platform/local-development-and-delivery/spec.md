# platform/local-development-and-delivery Specification

## MODIFIED Requirements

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
