#!/usr/bin/env ruby
# frozen_string_literal: true

require "yaml"

root = ARGV.fetch(0, "contracts")
path = File.join(root, "errors", "error-catalog.yaml")
catalog = YAML.safe_load(File.read(path), permitted_classes: [Time], aliases: false)
expected_identity = {
  "numericCode" => "six-digit immutable integer",
  "errorName" => "SCREAMING_SNAKE_CASE immutable name",
  "requestId" => "canonical request UUID",
  "correlationId" => "v1 compatibility alias equal to requestId"
}
expected_public_response_rules = {
  "allowed" => %w[
    type title status detail instance code numericCode errorName source requestId timestamp
    correlationId messageKey violations
  ],
  "forbidden" => %w[
    stackTrace exceptionClass cause sql token secret credential rawPayload unrestrictedExceptionMessage
  ]
}
expected_transport_defaults = %w[REST MESSAGING]
raise "catalog must be a mapping" unless catalog.is_a?(Hash)
raise "unsupported catalog version" unless catalog.fetch("version") == "1"
raise "unsupported problem media type" unless catalog.fetch("problemMediaType") == "application/problem+json"
raise "identity metadata is invalid" unless catalog.fetch("identity") == expected_identity
raise "publicResponseRules metadata is invalid" unless catalog.fetch("publicResponseRules") == expected_public_response_rules
raise "transportDefaults metadata is invalid" unless catalog.fetch("transportDefaults") == expected_transport_defaults
errors = catalog.fetch("errors")
raise "error catalog must contain errors" unless errors.is_a?(Array) && !errors.empty?

allowed_categories = %w[VALIDATION MISSING CONFLICT STATE BUSINESS_RULE DATA_CONSISTENCY COMMUNICATION AVAILABILITY INTERNAL]
allowed_layers = %w[INTERFACE APPLICATION DOMAIN PERSISTENCE MESSAGING INTEGRATION SECURITY INFRASTRUCTURE SHARED_RUNTIME]
allowed_retry_policies = %w[NEVER RETRY_AFTER REAUTHENTICATE IDEMPOTENT_RETRY RESYNC]
allowed_disclosure_policies = %w[PUBLIC RESOURCE_HIDDEN_WHEN_UNAUTHORIZED INTERNAL_REDACTED]
allowed_transports = %w[REST MESSAGING STARTUP SCHEDULED DEPENDENCY]
transport_defaults = catalog.fetch("transportDefaults")
raise "transportDefaults are missing" unless transport_defaults.is_a?(Array) && !transport_defaults.empty?
raise "unsupported default transport" unless transport_defaults.all? { |transport| allowed_transports.include?(transport) }
repository_root = File.expand_path("..", root)

java_runtime_path = File.join(repository_root, "libs", "errors", "src", "main", "java",
                              "com", "subhrodip", "placementportal", "errors", "ErrorCatalog.java")
kotlin_runtime_path = File.join(repository_root, "libs", "errors", "src", "main", "kotlin",
                                "com", "subhrodip", "placementportal", "errors", "ErrorCatalog.kt")
runtime_path = File.file?(kotlin_runtime_path) ? kotlin_runtime_path : java_runtime_path
runtime_source = File.read(runtime_path)
default_metadata = if runtime_path.end_with?(".kt")
                     runtime_source.match(
                       /private fun define\(.*?= define\(.*?,\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)",\s*severity,/m
                     )
                   else
                     runtime_source.match(
                       /return define\(code,\s*numericCode,\s*errorName,\s*title,\s*safeDetail,\s*messageKey,\s*httpStatus,\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)",/m
                     )
                   end
raise "runtime catalog defaults are missing" unless default_metadata
runtime_defaults = default_metadata.captures

definition_pattern = runtime_path.end_with?(".kt") ?
  /@JvmField\s+val\s+\w+\s*=\s*define\((.*?)\)\n/m :
  /public static final ErrorDefinition \w+ = define\((.*?)\);/m
runtime_definitions = runtime_source.scan(definition_pattern
).map do |(body)|
  fields = body.gsub(/\s+/, " ").match(
    /"([^"]+)",\s*(\d+),\s*"([A-Z][A-Z0-9]*(?:_[A-Z0-9]+)*)",\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)",\s*(\d+),\s*(?:"([^"]+)",\s*"([^"]+)",\s*"([^"]+)",\s*)?ErrorSeverity\.([A-Z]+),\s*RetryPolicy\.([A-Z_]+),\s*DisclosurePolicy\.([A-Z_]+),\s*ErrorLayer\.([A-Z_]+),\s*ErrorCategory\.([A-Z_]+)\s*\z/
  )
  raise "could not parse runtime error catalog definition: #{body}" unless fields
  captures = fields.captures
  source, owner, runbook = captures[7, 3]
  source, owner, runbook = runtime_defaults if source.nil?
  {
    "code" => captures[0], "numericCode" => captures[1].to_i, "errorName" => captures[2],
    "title" => captures[3], "safeDetail" => captures[4], "messageKey" => captures[5],
    "httpStatus" => captures[6].to_i, "source" => source, "owner" => owner, "runbook" => runbook,
    "severity" => captures[10], "retryPolicy" => captures[11],
    "disclosurePolicy" => captures[12], "layer" => captures[13], "category" => captures[14]
  }
end

fields_to_compare = %w[
  code numericCode errorName safeDetail messageKey title httpStatus source owner runbook
  severity retryPolicy disclosurePolicy layer category
]
runtime_by_name = runtime_definitions.to_h { |entry| [entry.fetch("errorName"), entry] }
catalog_by_name = errors.to_h { |entry| [entry.fetch("errorName"), entry] }
raise "runtime error catalog does not match contract catalog" unless runtime_by_name.keys.sort == catalog_by_name.keys.sort
runtime_by_name.each do |error_name, runtime_entry|
  contract_entry = catalog_by_name.fetch(error_name)
  fields_to_compare.each do |field|
    next if runtime_entry.fetch(field) == contract_entry.fetch(field)

    raise "runtime catalog mismatch for #{error_name}.#{field}: " \
          "runtime=#{runtime_entry.fetch(field).inspect} contract=#{contract_entry.fetch(field).inspect}"
  end
end

names = errors.map { |entry| entry.fetch("errorName") }
codes = errors.map { |entry| entry.fetch("numericCode") }
raise "duplicate errorName" unless names.uniq.length == names.length
raise "duplicate numericCode" unless codes.uniq.length == codes.length

errors.each do |entry|
  code = entry.fetch("numericCode").to_s
  raise "numericCode must be six digits: #{code}" unless code.match?(/\A\d{6}\z/)
  raise "errorName must be SCREAMING_SNAKE_CASE" unless entry.fetch("errorName").match?(/\A[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)*\z/)
  raise "code must be SCREAMING_SNAKE_CASE" unless entry.fetch("code").match?(/\A[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)*\z/)
  raise "safeDetail is missing or unbounded" unless entry.fetch("safeDetail").to_s.length.between?(1, 512)
  raise "httpStatus must be 4xx or 5xx" unless entry.fetch("httpStatus").between?(400, 599)
  raise "unsupported category" unless allowed_categories.include?(entry.fetch("category"))
  raise "unsupported layer" unless allowed_layers.include?(entry.fetch("layer"))
  raise "unsupported retry policy" unless allowed_retry_policies.include?(entry.fetch("retryPolicy"))
  raise "unsupported disclosure policy" unless allowed_disclosure_policies.include?(entry.fetch("disclosurePolicy"))
  raise "source is missing" if entry.fetch("source").to_s.empty?
  raise "owner is missing" if entry.fetch("owner").to_s.empty?
  transports = entry.fetch("transports", transport_defaults)
  raise "transports are missing" unless transports.is_a?(Array) && !transports.empty?
  raise "duplicate transport" unless transports.uniq.length == transports.length
  raise "unsupported transport" unless transports.all? { |transport| allowed_transports.include?(transport) }
  if entry.fetch("retryPolicy") == "RETRY_AFTER" && ![429, 503].include?(entry.fetch("httpStatus"))
    raise "RETRY_AFTER requires HTTP 429 or 503"
  end
  if entry.fetch("retryPolicy") == "REAUTHENTICATE" && ![401, 403].include?(entry.fetch("httpStatus"))
    raise "REAUTHENTICATE requires HTTP 401 or 403"
  end
  if entry.fetch("severity") == "CRITICAL" || entry.fetch("retryPolicy") != "NEVER" || %w[DATA_CONSISTENCY AVAILABILITY].include?(entry.fetch("category"))
    raise "runbook required for operational error #{entry.fetch("errorName")}" if entry["runbook"].to_s.empty?
  end
  if entry["runbook"] && !File.file?(File.join(repository_root, entry["runbook"]))
    raise "runbook does not exist: #{entry["runbook"]}"
  end
end

puts "error catalog checks passed: #{errors.length} definitions"
