# gateway-service

Public ingress, JWT validation, routing, correlation IDs, rate limiting, and no business state.

All public routes are under `/api/v1`. `/api/v1/health` is anonymous; business
routes require a bearer token issued by the configured Keycloak realm. The
gateway forwards `X-Correlation-Id`, `traceparent`, `Authorization`, and
`X-Access-Reason` to platform access. The in-memory rate limiter is per
instance, evicts expired windows, and has a finite key budget; a full budget
fails closed with a governed rate-limit response. Use a shared limiter before
horizontal scaling.

JWT issuer, API audience, and Keycloak JWKS URL are required environment
variables with no application defaults. The local profile supplies synthetic
values explicitly; deployments must provide their own values. Production also
requires `MFA_ASSURANCE_SOURCE=authenticator-backed`; the local realm's
password-backed `synthetic-test-only` assurance is never production evidence.
