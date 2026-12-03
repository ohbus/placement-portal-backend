#!/usr/bin/env bash
# Internal implementation of `make contracts`; invoke the Make target for repository workflow.
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"

find "$repo_root/contracts" -name '*.json' -print0 |
  while IFS= read -r -d '' file; do
    node -e 'JSON.parse(require("fs").readFileSync(process.argv[1], "utf8"))' "$file"
  done

ruby -e 'require "yaml"; ARGV.each { |file| YAML.safe_load(File.read(file), permitted_classes: [Time], aliases: false) }' \
  $(find "$repo_root/contracts" -name '*.yaml' -print)

python3 "$repo_root/scripts/check-contracts.py" "$repo_root/contracts"
python3 "$repo_root/scripts/check-synthetic-journey.py" "$repo_root/contracts"
python3 "$repo_root/scripts/check-recovery-evidence.py" "$repo_root/contracts"
python3 "$repo_root/scripts/check-contract-compatibility.py" "$repo_root/contracts"
ruby "$repo_root/scripts/check-ownership.rb" "$repo_root/contracts"
ruby "$repo_root/scripts/check-error-catalog.rb" "$repo_root/contracts"
bash "$repo_root/scripts/verify-domain-docs.sh"

echo "contract syntax checks passed"
