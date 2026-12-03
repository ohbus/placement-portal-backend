# finance-service

Fee definitions, student receivables, manual receipts, payments, and reconciliation.

Finance owns the institution-scoped fee and payment contracts and the
deterministic local payment adapter. Payment commands and callbacks use scoped
idempotency, append-only audit evidence, and explicit pending, succeeded,
failed, and reconciled states; external payment providers are out of scope.
Operators record manual receipts with an institution-scoped idempotency key;
the command immediately reconciles the selected demand without invoking any
external payment provider.

## State machines

* A demand is accepted only when its fee structure, institution, academic-term,
  and eligible-student records match. A demand starts `OUTSTANDING`, carries
  its concession and due date, and becomes `PAID` only when its outstanding
  balance reaches zero.
* Instalments are created as `DUE`; their amounts may not exceed the demand's
  remaining balance. A demand's balance is always calculated as amount minus
  concession minus collected receipts.
* Local payment commands accept `PENDING`, `SUCCESS`, or `FAIL` outcomes and
  persist `PENDING`, `SUCCEEDED`, or `FAILED` states. A callback may move a
  pending payment to `SUCCEEDED`, `FAILED`, or `RECONCILED`; only collected
  states create one receipt and reduce the demand balance.
* Manual receipts use the deterministic `manual:<idempotency-key>` reference,
  enter `RECONCILED`, and never call an external gateway. Provider-reference or
  amount conflicts are quarantined without changing the demand.

Every command and callback requires an institution-scoped idempotency key.
Retries with the same intent return the original result; a changed intent is a
conflict. Outbox delivery retries twice at a 30-second delay before `DLQ`, and
authorized replay resets only the selected institution-scoped event. The
synthetic examples in `contracts/fixtures/finance-examples.json` are checked by
`make contracts`; they contain UUIDs and local adapter values only, never
credentials or external provider calls.

## Verification evidence

`FinanceControllerTest` proves that every command and replay path rejects a
foreign institution before opening storage. `FinanceServiceIntegrationTest`
covers collection counters, append-only audit/outbox rows, W3C correlation and
trace context, duplicate/conflicting callbacks, accounting retry/DLQ/replay,
and projection recovery without a second receipt. `FinanceStructuredLogTest`
and `logback.xml` enforce bounded JSON-safe correlation logs with no amounts,
provider references, reasons, credentials, SQL, or exception text.
