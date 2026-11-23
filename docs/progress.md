# Progress Tracking

The OpenSpec `tasks.md` file is the single progress tracker for this repository. It records dependency order, implementation work, verification gates, and follow-up work. Do not maintain a parallel checklist in `docs/` or a service README.

Use the OpenSpec skill/CLI internally to inspect current task state, and use
`make openspec` for repository validation. Mark a task complete only after its
implementation and verification are complete.
