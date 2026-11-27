# ADR-004: Optimistic locking for stock, with fast in-process retries

* Status: Accepted · Date: 2026-10-29

## Context
1000 customers may try to buy the last 100 units at the same moment. A read-modify-write without protection loses
updates (two readers see 1 left, both sell it): overselling.

## Decision
`Product` has a JPA `@Version` column. Hibernate updates with `WHERE sku = ? AND version = ?`; a concurrent writer
that read the same version updates 0 rows and fails. The inbox dispatcher re-runs the **whole transaction**
(inbox row + reservation + outbox reply) up to 8 times with jittered backoff on `ConcurrencyFailureException`;
only after that does the message fall back to the delayed retry topics. `CHECK (available >= 0)` is the last line of
defence. Reservations are all-or-nothing across lines, and SKUs are touched in a stable order.

## Measured (OversellingIT, 64 threads, real Postgres)
| Orders | Stock | Reserved | Rejected | Conflicts re-run | Escalated to retry | Time |
|---|---|---|---|---|---|---|
| 1000 | 100 | **100** | **900** | 775 | 46 | ~5 s |

## Alternatives
| Approach | Pros | Cons |
|---|---|---|
| Optimistic `@Version` (chosen) | no locks held while reading; scales when contention is low; works across any number of rows | wasted work and retries under heavy contention on one row |
| Pessimistic `SELECT ... FOR UPDATE` | no retries, queues fairly | holds row locks for the whole transaction; deadlock risk with many rows |
| Atomic conditional update `UPDATE ... SET available = available - q WHERE sku = ? AND available >= q` | one statement, the fastest for a single counter | per-row only; all-or-nothing across lines needs care |
| Redis/DECR reservation tokens | very fast | second source of truth to reconcile |

## Consequences
The e2e throughput run shows `RESERVE_STOCK` as the slowest step under saturating load on 4 hot SKUs - the expected
cost of optimistic concurrency under contention. For a flash sale the right move is the atomic conditional update or
sharding the SKU's stock into buckets.
