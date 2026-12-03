#!/usr/bin/env bash
# Internal implementation of `make privacy`; invoke the Make target for repository workflow.
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
privacy_dir="$repo_root/contracts/privacy"

find "$privacy_dir" -name '*.json' -print0 |
  while IFS= read -r -d '' file; do
    node -e 'JSON.parse(require("fs").readFileSync(process.argv[1], "utf8"))' "$file"
  done

ruby -e 'require "yaml"; ARGV.each { |file| YAML.safe_load(File.read(file), permitted_classes: [Time], aliases: false) }' \
  "$privacy_dir/policies.yaml" "$privacy_dir/data-inventory.yaml" \
  "$privacy_dir/installations.yaml" "$privacy_dir/hooks.yaml" "$privacy_dir/subprocessors.yaml"

ruby - "$privacy_dir/policies.yaml" "$privacy_dir/data-inventory.yaml" <<'RUBY'
require "yaml"
load_yaml = ->(path) { YAML.safe_load(File.read(path), permitted_classes: [Time], aliases: false) }
policies = load_yaml.call(ARGV[0])["policies"].to_h { |policy| [policy["id"], policy] }
load_yaml.call(ARGV[1])["owners"].each do |owner|
  policy = policies.fetch(owner.fetch("policy"))
  abort "policy owner mismatch for #{owner.fetch("service")}" unless policy.fetch("owners").include?(owner.fetch("service"))
end
RUBY

node - "$privacy_dir/data-inventory.yaml" <<'NODE'
const fs = require('fs');
const yaml = fs.readFileSync(process.argv[2], 'utf8');
for (const field of ['requiredWorkflowFields:', 'owners:', 'telemetry:', 'prohibited:']) {
  if (!yaml.includes(field)) throw new Error(`privacy inventory missing ${field}`);
}
for (const owner of ['admissions-student-service', 'academics-attendance-service', 'finance-service', 'assessment-result-service', 'communication-service', 'document-service', 'analytics-service', 'platform-access-service', 'gateway-service', 'audit-service']) {
  if (!yaml.includes(`service: ${owner}`)) throw new Error(`privacy inventory missing ${owner}`);
}
NODE

node -e 'const f = JSON.parse(require("fs").readFileSync(process.argv[1], "utf8")); if (!f.synthetic || f.scenarios.length < 10 || !f.expected.auditTombstones || f.expected.regulatorEndpoint) process.exit(1)' \
  "$repo_root/contracts/fixtures/privacy-acceptance.json"

echo "privacy contract checks passed"
