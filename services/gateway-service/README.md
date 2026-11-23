# gateway-service

Public ingress, JWT validation, routing, correlation IDs, rate limiting, and no business state.

All public routes are under `/api/v1`. `/api/v1/health` is anonymous; business
routes require a bearer token issued by the configured Keycloak realm. The
gateway forwards `X-Correlation-Id`, `traceparent`, `Authorization`, and
`X-Access-Reason` to platform access. The local rate limiter is per instance.
