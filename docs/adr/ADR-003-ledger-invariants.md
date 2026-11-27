# ADR-003: Double-entry ledger with invariants enforced in code AND in Postgres; append-only; JDBC

* Status: Accepted · Date: 2026-10-29

## Context
The ledger is the system of record for money. Two invariants must never break: every entry balances
(`sum(debits) == sum(credits)`, at least two lines, one currency), and history is immutable. A bug in one service
release, a hand-written SQL fix or a future refactor must not be able to violate them.

## Decision
1. **Code:** `JournalEntryDraft`'s constructor rejects unbalanced entries - an invalid entry cannot exist in memory.
   Posting rules are pure functions (`PostingRules`) and 100% unit tested.
2. **Database:** a `DEFERRABLE INITIALLY DEFERRED` constraint trigger re-checks every entry at `COMMIT` (after all its
   lines are inserted). `BEFORE UPDATE/DELETE/TRUNCATE` triggers make `journal_entry`/`journal_line` append-only.
   Corrections are **reversing entries** (`reverses_entry_id UNIQUE`: an entry can be reversed once).
3. **Idempotency:** `external_ref` (`order:<id>:capture`) is `UNIQUE`; `INSERT ... ON CONFLICT DO NOTHING RETURNING`
   makes duplicate commands return the existing entry without an exception.
4. **Balances:** materialized running totals updated with atomic increments (`balance = balance + ?`), accounts
   updated in id order so concurrent postings cannot deadlock. Reconciliation recomputes them from lines.
5. **Concurrency per order:** `pg_advisory_xact_lock(hash(orderId))` serialises capture vs. a racing compensation.
6. **JDBC, not JPA**, for this service: every statement that moves money is visible SQL; aggregates are SQL-native.

## Accounting model
```
CAPTURE  DR customer-funds (asset) A | CR merchant (liability) A-F | CR platform-fees (revenue) F
REFUND   DR merchant A-F | DR refunds (contra-revenue) F | CR customer-funds A
REVERSAL mirror of CAPTURE (saga compensation)
```

## Consequences
* `LedgerDatabaseInvariantsIT` proves Postgres refuses unbalanced/single-line/edited/deleted/truncated entries even
  via raw SQL. `LedgerServiceIT` proves 60 concurrent postings to one hot account lose no update.
* Hot-account contention (all captures touch `merchant:acme`) is the scaling limit; the classic fix is sharding a hot
  account into N sub-accounts summed on read (documented in the guide's scaling section).
