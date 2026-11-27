# ADR-002: Money is a `long` of minor units plus an ISO-4217 currency

* Status: Accepted · Date: 2026-10-29

## Context
`0.1 + 0.2 == 0.30000000000000004` in IEEE-754 doubles. Rounding errors in payments become real money, failed
reconciliations and audit findings. Currencies also differ in precision (JPY 0 decimals, USD 2, KWD 3).

## Decision
* `com.ledgerflow.money.Money(long amountMinor, String currency)` everywhere: domain, events, APIs, database
  (`BIGINT`). Currency validated against `java.util.Currency`.
* Arithmetic via `Math.addExact` / `multiplyExact`: overflow throws instead of wrapping.
* Percentages are integer **basis points**; division uses `BigDecimal` with `HALF_EVEN` (banker's rounding) only at
  the single point where a fraction must be rounded (the fee).
* `allocate(ratios...)` splits without losing a cent (largest-remainder).
* An ArchUnit rule fails the build if any field in `com.ledgerflow..` is `double`, `float`, `Double` or `Float`.
  (Even the chaos knobs of the mock provider are integer percents.)

## Alternatives
* `BigDecimal` everywhere - exact, but slower, easy to misuse (`equals` vs `compareTo`, scale), awkward in JSON.
* Joda-Money / JSR-354 Moneta - good libraries; the project keeps the concept visible for learning, and the type is
  ~150 lines.

## Consequences
* Every API returns `amountMinor` and a pre-formatted `amount`/`price` string; clients never do float maths
  (the web console formats with integer division too).
* `long` covers ±9.2e18 minor units - ample for a single amount; aggregate reporting would move to `NUMERIC`.
