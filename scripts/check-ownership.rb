#!/usr/bin/env ruby
# Internal helper for `make contracts`; invoke the Make target for repository workflow.
require "yaml"

root = ARGV.fetch(0)
load_yaml = ->(path) { YAML.safe_load(File.read(path), permitted_classes: [Time], aliases: false) }
map = load_yaml.call(File.join(root, "ownership/service-map.yaml"))["services"]
commands = load_yaml.call(File.join(root, "ownership/commands.yaml"))["commands"]
events = load_yaml.call(File.join(root, "ownership/events.yaml"))["events"]
known = map.keys
map.each do |service, definition|
  abort "#{service} has no contract" if definition["contract"].to_s.empty?
end
(commands + events).each do |entry|
  owner = entry.fetch("owner")
  abort "unknown owner #{owner}" unless known.include?(owner)
  if entry.key?("path") && entry["path"].start_with?("/api/v1/") == false
    abort "unversioned command path #{entry["path"]}"
  end
end
abort "no command contracts" if commands.empty?
abort "no event contracts" if events.empty?
puts "ownership, scope, and command/event contract checks passed"
