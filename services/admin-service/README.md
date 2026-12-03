# admin-service

Provider BFF and bundled Angular control-plane SPA. It owns no academic truth.

The BFF exposes provider-scoped control-plane health, identity metadata, broker/DLQ
status, KPI freshness, dashboard links, and visible institution scope. Every global
read requires a recent MFA claim and a recorded access reason; institution reads
must match the institution claim. Business mutation screens are intentionally absent.

The durable privacy routes are owned by audit-service; this service only presents
provider control-plane status and links, never privacy data or document bytes.

Replay command acknowledgements are stored in the private `admin` PostgreSQL
database, including the bounded access reason and optional W3C trace context
needed to correlate an accepted command. Compose provisions the database and applies Flyway migrations through
dedicated one-shot services. Provide separate `ADMIN_DB_PASSWORD` and
`ADMIN_RUNTIME_DB_PASSWORD` values to override the local example credentials.
Outside Compose, provision the `admin` database and migrate it before starting
the service with `DATASOURCES_DEFAULT_URL`, `DATASOURCES_DEFAULT_USERNAME`, and
`DATASOURCES_DEFAULT_PASSWORD` for the runtime login. Configure the trusted JWT
issuer, audience, and JWKS URL, and set `MFA_ASSURANCE_SOURCE=authenticator-backed`
for non-local deployments.

## Local UI

The Angular workspace lives in `frontend/`. Run `npm ci` followed by `npm run build`
for the production bundle, or `npm start` for a development server with `/api`
requests proxied to `http://localhost:8090`. The UI contains only provider-control
views: service health, broker/DLQ status, KPI freshness, dashboards, and an explicit
institution-scope check. It has no applicant, student, faculty, or academic mutation
screen.

To package the generated bundle into the service resources, run:

```shell
./gradlew :services:admin-service:build -PincludeAdminUi=true
```

Without `-PincludeAdminUi=true`, the small checked-in static fallback remains in the
fat JAR. The build always uses `npm ci --ignore-scripts --legacy-peer-deps` when the
UI flag is enabled; no credentials or API tokens are bundled.

`make contracts` verifies the generated provider client against the versioned
OpenAPI operation IDs and routes. Refresh it after contract changes with:

```shell
cd services/admin-service/frontend
npm run generate:client
```

The refresh command records the contract SHA-256 in
`src/generated/admin-api.ts`; keep business mutation routes out of the UI.
