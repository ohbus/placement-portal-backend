# admin-service

Provider BFF and bundled Angular control-plane SPA. It owns no academic truth.

The BFF exposes provider-scoped control-plane health, identity metadata, broker/DLQ
status, KPI freshness, dashboard links, and visible institution scope. Every global
read requires a recent MFA claim and a recorded access reason; institution reads
must match the institution claim. Business mutation screens are intentionally absent.

The durable privacy routes are owned by audit-service; this service only presents
provider control-plane status and links, never privacy data or document bytes.
