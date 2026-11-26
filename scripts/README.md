# Repository Scripts Steering Guide

Scripts here are deterministic repository checks and developer conveniences. They must be safe to run from CI and must not create credentials or mutate production systems.

They are internal helpers. Use the corresponding root Make target (`make
contracts`, `make privacy`, `make architecture`, `make telemetry`, `make
format`, `make imports`, or `make check`) as the supported interface.
