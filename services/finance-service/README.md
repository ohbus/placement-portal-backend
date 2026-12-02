# finance-service

Fee definitions, student receivables, manual receipts, payments, and reconciliation.

Finance owns the institution-scoped fee and payment contracts and the
deterministic local payment adapter. Payment commands and callbacks use scoped
idempotency, append-only audit evidence, and explicit pending, succeeded,
failed, and reconciled states; external payment providers are out of scope.
Operators record manual receipts with an institution-scoped idempotency key;
the command immediately reconciles the selected demand without invoking any
external payment provider.
