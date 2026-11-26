# Rate limit exceeded

Confirm the bounded gateway rate-limit metric and retry window. Do not log authorization headers or expose limiter keys. Retry after the response header delay; use a shared limiter before scaling the gateway horizontally.
