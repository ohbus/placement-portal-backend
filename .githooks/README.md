# Git Hooks Steering Guide

Repository hooks run fast local checks only. CI remains authoritative and runs the same checks in a clean environment.

The hooks delegate to `make check` and `make ci`; install them with the normal
Git hooks setup used by the repository tooling.
