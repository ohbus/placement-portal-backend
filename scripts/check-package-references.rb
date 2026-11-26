#!/usr/bin/env ruby
# Internal implementation of `make imports`; invoke the Make target for repository workflow.

root = File.expand_path("..", __dir__)
pattern = /(?<![A-Za-z0-9_])(?:java|com|org|io|javax|jakarta|net|sun)\.[A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)+/
violations = []

Dir.glob(File.join(root, "{services,libs}", "**", "*.{java,kt}")).sort.each do |path|
  File.foreach(path).with_index(1) do |line, number|
    next if line.match?(/^\s*(?:package|import)\b/)

    line.scan(pattern) do |match|
      violations << "#{path}:#{number}: #{match}"
    end
  end
end

if violations.empty?
  puts "package reference checks passed"
  exit 0
end

warn "fully qualified package references found; use imports instead:"
warn violations.join("\n")
exit 1
