# ADR-011: Never call an external system inside a database transaction

* Status: Accepted · Date: 2026-10-29

## Context
A charge at the payment provider can take seconds or time out. Holding a DB transaction open during that call keeps a
connection and row locks busy (pool exhaustion, lock waits), and when the transaction finally rolls back the external
effect (money moved) does not roll back with it.

## Decision
Payment commands run in three steps (handler with `transactional() = false`):
1. **tx 1** - insert or find the payment as `PROCESSING` (unique per order). Commit.
2. **provider call** - no transaction; idempotency key `order:<id>:charge`.
3. **tx 2** - apply the result, insert the inbox row, write the reply to the outbox. Commit.

A crash between steps is safe: redelivery finds `PROCESSING` and calls the provider again with the same key, which
returns the original charge. Async results arrive by webhook; a reconciler polls the provider for payments stuck in
`PROCESSING` (webhooks can be lost). The same claim-send-mark shape is used for e-mails (notification-service).

## Consequences
"Whoever moves the payment out of PROCESSING publishes the reply" - so in rare races (webhook vs. step 3) the saga
may receive the same answer twice; it ignores the second one.
