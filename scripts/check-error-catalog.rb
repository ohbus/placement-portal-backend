#!/usr/bin/env ruby
# frozen_string_literal: true

require "yaml"

root = ARGV.fetch(0, "contracts")
path = File.join(root, "errors", "error-catalog.yaml")
catalog = YAML.load_file(path)
errors = catalog.fetch("errors")
raise "error catalog must contain errors" unless errors.is_a?(Array) && !errors.empty?

allowed_categories = %w[VALIDATION MISSING CONFLICT STATE BUSINESS_RULE DATA_CONSISTENCY COMMUNICATION AVAILABILITY INTERNAL]
allowed_layers = %w[INTERFACE APPLICATION DOMAIN PERSISTENCE MESSAGING INTEGRATION SECURITY INFRASTRUCTURE SHARED_RUNTIME]
allowed_retry_policies = %w[NEVER RETRY_AFTER REAUTHENTICATE IDEMPOTENT_RETRY RESYNC]
allowed_disclosure_policies = %w[PUBLIC RESOURCE_HIDDEN_WHEN_UNAUTHORIZED INTERNAL_REDACTED]
allowed_transports = %w[REST MESSAGING STARTUP SCHEDULED DEPENDENCY]
transport_defaults = catalog.fetch("transportDefaults", [])
raise "transportDefaults are missing" unless transport_defaults.is_a?(Array) && !transport_defaults.empty?
raise "unsupported default transport" unless transport_defaults.all? { |transport| allowed_transports.include?(transport) }
repository_root = File.expand_path("..", root)

runtime_path = File.join(repository_root, "libs", "errors", "src", "main", "java",
                         "com", "subhrodip", "placementportal", "errors", "ErrorCatalog.java")
runtime_definitions = File.read(runtime_path).scan(
  /public static final ErrorDefinition \w+ = define\(\s*"[^"]+",\s*(\d+),\s*"([A-Z][A-Z0-9]*(?:_[A-Z0-9]+)*)"/m
).map { |numeric_code, error_name| [numeric_code.to_i, error_name] }
catalog_definitions = errors.map { |entry| [entry.fetch("numericCode"), entry.fetch("errorName")] }
raise "runtime error catalog does not match contract catalog" unless runtime_definitions.sort == catalog_definitions.sort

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
  transports = entry["transports"] || catalog.fetch("transportDefaults", [])
  raise "transports are missing" unless transports.is_a?(Array) && !transports.empty?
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
