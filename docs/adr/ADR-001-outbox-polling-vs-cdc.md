# ADR-001: Transactional outbox with a polling relay (Debezium CDC as the documented alternative)

* Status: Accepted · Date: 2026-10-29

## Context
A service must change its database **and** publish an event. Doing both directly ("dual write") loses events: if the
process dies after `COMMIT` but before `kafka.send()`, the change exists and nobody hears about it; send first, and
a rollback leaves an event for a change that never happened. Kafka transactions cannot help - they do not span
Postgres.

## Decision
Every producer writes an `outbox_event` row in the **same local transaction** as the business change
(`libs/outbox-starter`). A relay publishes unsent rows to Kafka and marks them `sent_at` after `acks=all`.

* **Ordering:** a Postgres advisory lock (`pg_try_advisory_xact_lock`) makes exactly one relay per database active;
  rows go out in `id` order with key = aggregate id; the producer is idempotent (`enable.idempotence=true`,
  `max.in.flight=5`), which preserves order even across internal retries; the relay stops at the first failed send.
* **Latency:** an after-commit hook wakes the relay immediately, so the poll interval is only a fallback.
* **Delivery:** at-least-once. A crash after the broker ack but before `sent_at` re-publishes; consumers dedupe.
* **Tracing:** the `traceparent` is stored with the row and restored while publishing.

## Alternatives
| | Polling relay (chosen) | Debezium CDC (log tailing) |
|---|---|---|
| Moving parts | none extra | Kafka Connect cluster + connector + replication slot |
| Latency | ms (after-commit wake-up) | ms (WAL streaming) |
| DB load | small indexed query on a partial index | none on tables; WAL retention risk if connector is down |
| Ordering | advisory-lock leader + id order | WAL order (commit order) |
| Ops on a 24 GB free VM | trivial | +1-2 GB RAM, more failure modes |
| Learning value | outbox mechanics are explicit and testable | learn Connect operations |

**Subtle point:** `BIGSERIAL` ids are assigned at insert time, not commit time, so across *different* aggregates a
higher id can commit first. Per aggregate this cannot happen here, because writes to one aggregate are serialised by
row locks - so per-aggregate order (the only order Kafka guarantees anyway) holds. CDC reads in commit order and
avoids this reasoning entirely; it is the upgrade path at higher scale.

## Consequences
* Proven by `OutboxRelayIT`: crash before publish, crash after publish before mark (duplicate), per-aggregate order on
  one partition, single active relay, stop-at-first-failure, cleanup.
* Requires idempotent consumers (ADR-006).
* Sent rows are deleted after 3 days to keep the table small.
