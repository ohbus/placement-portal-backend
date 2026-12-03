#!/usr/bin/env ruby

require "json"

root = File.expand_path("..", __dir__)

def read(root, path)
  File.read(File.join(root, path))
end

def require_text(content, text, path)
  abort "missing #{text.inspect} in #{path}" unless content.include?(text)
end

def forbid_text(content, text, path)
  abort "forbidden #{text.inspect} in #{path}" if content.include?(text)
end

def require_value(actual, expected, description)
  abort "#{description}: expected #{expected.inspect}, got #{actual.inspect}" unless actual == expected
end

gateway = read(root, "services/gateway-service/src/main/resources/application.yml")
platform = read(root, "services/platform-access-service/src/main/resources/application.yml")
admin = read(root, "services/admin-service/src/main/resources/application.yml")
gateway_local = read(root, "services/gateway-service/src/main/resources/application-local.yml")
platform_local = read(root, "services/platform-access-service/src/main/resources/application-local.yml")
admin_local = read(root, "services/admin-service/src/main/resources/application-local.yml")
observability = read(root, "infra/observability/application-defaults.yml")
realm = JSON.parse(read(root, "infra/keycloak/realm-export.json"))
identity_spec = read(root, "openspec/changes/bootstrap-india-hei-erp-mvp/specs/platform/identity-and-authorization/spec.md")
delivery_spec = read(root, "openspec/changes/bootstrap-india-hei-erp-mvp/specs/platform/local-development-and-delivery/spec.md")
observability_spec = read(root, "openspec/changes/bootstrap-india-hei-erp-mvp/specs/platform/observability-and-slos/spec.md")
gateway_readme = read(root, "services/gateway-service/README.md")
platform_readme = read(root, "services/platform-access-service/README.md")
operations = read(root, "docs/operations.md")
compose = read(root, "infra/compose/docker-compose.yml")

jwt_env = [
  "${MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_ISSUER}",
  "${MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_AUDIENCE}",
  "${MICRONAUT_SECURITY_TOKEN_JWT_SIGNATURES_JWKS_KEYCLOAK_URL}"
]
required_base_env = "${OTEL_EXPORTER_OTLP_ENDPOINT}"
required_mfa_source = "${MFA_ASSURANCE_SOURCE}"

{
  "gateway application.yml" => gateway,
  "platform application.yml" => platform
}.each do |path, content|
  jwt_env.each { |value| require_text(content, value, path) }
  require_text(content, "not-before: true", path)
  require_text(content, required_base_env, path)
  require_text(content, "mfa-assurance-source: #{required_mfa_source}", path)
  forbid_text(content, "OTEL_EXPORTER_OTLP_ENDPOINT:http://localhost:4317", path)
  forbid_text(content, "http://localhost:4317", path)
  forbid_text(content, "synthetic-test-only", path)
  forbid_text(content, "MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_ISSUER:", path)
  forbid_text(content, "MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_AUDIENCE:", path)
  forbid_text(content, "MICRONAUT_SECURITY_TOKEN_JWT_SIGNATURES_JWKS_KEYCLOAK_URL:", path)
end

{
  "admin application.yml" => admin,
  "observability defaults" => observability
}.each do |path, content|
  require_text(content, required_base_env, path)
  forbid_text(content, "OTEL_EXPORTER_OTLP_ENDPOINT:http://localhost:4317", path)
  forbid_text(content, "http://localhost:4317", path)
end

{
  "gateway application-local.yml" => gateway_local,
  "platform application-local.yml" => platform_local,
  "admin application-local.yml" => admin_local
}.each do |path, content|
  require_text(content, "otlp-endpoint: ${OTEL_EXPORTER_OTLP_ENDPOINT:http://localhost:4317}", path)
end
require_text(gateway_local, "mfa-assurance-source: synthetic-test-only", "gateway application-local.yml")
require_text(platform_local, "mfa-assurance-source: synthetic-test-only", "platform application-local.yml")

[
  "http://localhost:8180/realms/placement-portal-local",
  "placement-portal-api",
  "http://localhost:8180/realms/placement-portal-local/protocol/openid-connect/certs"
].each do |value|
  require_text(gateway_local, value, "gateway application-local.yml")
  require_text(platform_local, value, "platform application-local.yml")
end

require_text(compose, "MICRONAUT_ENVIRONMENTS: local", "infra/compose/docker-compose.yml")
require_text(compose, "MFA_ASSURANCE_SOURCE: synthetic-test-only", "infra/compose/docker-compose.yml")
require_text(compose, "OTEL_EXPORTER_OTLP_ENDPOINT: http://alloy:4317", "infra/compose/docker-compose.yml")
require_text(compose, "MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_AUDIENCE: placement-portal-api",
             "infra/compose/docker-compose.yml")
academics_service = compose[/^  academics-attendance-service:.*?(?=^  [a-z0-9-]+:\s*$|\z)/m]
abort "academics-attendance-service Compose definition is missing" unless academics_service
[
  "MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_ISSUER:",
  "MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_AUDIENCE:",
  "MICRONAUT_SECURITY_TOKEN_JWT_SIGNATURES_JWKS_KEYCLOAK_URL:"
].each do |setting|
  require_text(academics_service, setting, "academics-attendance-service Compose JWT configuration")
end
assessment_service = compose[/^  assessment-result-service:.*?(?=^  [a-z0-9-]+:\s*$|\z)/m]
abort "assessment-result-service Compose definition is missing" unless assessment_service
[
  "MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_ISSUER:",
  "MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_AUDIENCE:",
  "MICRONAUT_SECURITY_TOKEN_JWT_SIGNATURES_JWKS_KEYCLOAK_URL:"
].each do |setting|
  require_text(assessment_service, setting, "assessment-result-service Compose JWT configuration")
end

require_value(realm.dig("attributes", "mfa_assurance_mode"), "synthetic-test-only",
              "local Keycloak realm MFA mode")
provider_admin = realm.fetch("users").find { |user| user["username"] == "provider-admin" }
abort "local Keycloak provider-admin fixture is missing" unless provider_admin
require_value(provider_admin["id"], "00000000-0000-0000-0000-0000000000f1",
              "local Keycloak provider-admin immutable subject")
require_value(provider_admin.dig("attributes", "mfa_assurance"), ["MFA_RECENT"],
              "local Keycloak provider-admin MFA claim")
require_value(provider_admin.dig("attributes", "mfa_assurance_source"), ["synthetic-test-only"],
              "local Keycloak provider-admin MFA source")
privacy_subject = realm.fetch("users").find { |user| user["username"] == "privacy-subject" }
abort "local Keycloak privacy-subject fixture is missing" unless privacy_subject
require_value(privacy_subject["id"], "00000000-0000-0000-0000-0000000000f2",
              "local Keycloak privacy-subject immutable subject")
require_value(privacy_subject.dig("attributes", "institution_id"),
              ["00000000-0000-0000-0000-000000000001"],
              "local Keycloak privacy-subject institution scope")
require_value(privacy_subject.dig("attributes", "privacy_subject_verified"), ["true"],
              "local Keycloak privacy-subject verification claim")
require_value(privacy_subject.dig("attributes", "privacy_challenge_id"),
              ["00000000-0000-0000-0000-0000000000c1"],
              "local Keycloak privacy-subject fixed challenge")
require_value(privacy_subject.dig("attributes", "privacy_verification_expires_at"), ["2099-01-01T00:00:00Z"],
              "local Keycloak privacy-subject verification expiry")
require_value(privacy_subject.dig("credentials", 0, "value"), "example-only-change-me",
              "local Keycloak privacy-subject synthetic password")

mappers = realm.fetch("clients").flat_map { |client| client.fetch("protocolMappers", []) }
mfa_mapper = mappers.find { |mapper| mapper.dig("config", "claim.name") == "mfa_assurance" }
source_mapper = mappers.find { |mapper| mapper.dig("config", "claim.name") == "mfa_assurance_source" }
roles_mapper = mappers.find { |mapper| mapper.dig("config", "claim.name") == "roles" }
privacy_verified_mapper = mappers.find { |mapper| mapper.dig("config", "claim.name") == "privacy_subject_verified" }
privacy_challenge_mapper = mappers.find { |mapper| mapper.dig("config", "claim.name") == "privacy_challenge_id" }
privacy_expiry_mapper = mappers.find { |mapper| mapper.dig("config", "claim.name") == "privacy_verification_expires_at" }
abort "local Keycloak MFA mapper is missing" unless mfa_mapper
abort "local Keycloak MFA source mapper is missing" unless source_mapper
abort "local Keycloak realm roles mapper is missing" unless roles_mapper
abort "local Keycloak privacy verification mapper is missing" unless privacy_verified_mapper
abort "local Keycloak privacy challenge mapper is missing" unless privacy_challenge_mapper
abort "local Keycloak privacy expiry mapper is missing" unless privacy_expiry_mapper
require_value(mfa_mapper.dig("config", "user.attribute"), "mfa_assurance",
              "local Keycloak MFA mapper source attribute")
require_value(mfa_mapper.dig("config", "access.token.claim"), "true",
              "local Keycloak MFA mapper access-token claim")
require_value(source_mapper.dig("config", "user.attribute"), "mfa_assurance_source",
              "local Keycloak MFA source mapper source attribute")
require_value(source_mapper.dig("config", "access.token.claim"), "true",
              "local Keycloak MFA source mapper access-token claim")
require_value(roles_mapper["protocolMapper"], "oidc-usermodel-realm-role-mapper",
              "local Keycloak realm roles mapper type")
require_value(roles_mapper.dig("config", "multivalued"), "true",
              "local Keycloak realm roles mapper multivalued claim")
require_value(roles_mapper.dig("config", "access.token.claim"), "true",
              "local Keycloak realm roles mapper access-token claim")
{
  privacy_verified_mapper => ["privacy_subject_verified", "privacy_subject_verified"],
  privacy_challenge_mapper => ["privacy_challenge_id", "privacy_challenge_id"],
  privacy_expiry_mapper => ["privacy_verification_expires_at", "privacy_verification_expires_at"]
}.each do |mapper, (attribute, claim)|
  require_value(mapper.dig("config", "user.attribute"), attribute,
                "local Keycloak #{claim} mapper source attribute")
  require_value(mapper.dig("config", "access.token.claim"), "true",
                "local Keycloak #{claim} mapper access-token claim")
end

require_text(identity_spec, "MFA_ASSURANCE_SOURCE=authenticator-backed", "identity-and-authorization spec")
require_text(identity_spec, "synthetic-test-only", "identity-and-authorization spec")
require_text(delivery_spec, "OTEL_EXPORTER_OTLP_ENDPOINT", "local-development-and-delivery spec")
require_text(delivery_spec, "authenticator-backed", "local-development-and-delivery spec")
require_text(observability_spec, "OTEL_EXPORTER_OTLP_ENDPOINT", "observability-and-slos spec")
require_text(gateway_readme, "MFA_ASSURANCE_SOURCE=authenticator-backed", "gateway README")
require_text(platform_readme, "MFA_ASSURANCE_SOURCE=authenticator-backed", "platform README")
require_text(operations, "MFA_ASSURANCE_SOURCE=authenticator-backed", "operations guide")

puts "security configuration passed"
