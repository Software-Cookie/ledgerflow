# ADR-006: Idempotency everywhere - inbox, Idempotency-Key, provider keys, tombstones

* Status: Accepted · Date: 2026-10-29

## Context
With at-least-once delivery every message can arrive twice, late, or after its compensation. Clients retry HTTP calls
after timeouts. The payment provider can charge and then time out. "Exactly-once" end to end does not exist; what we
need is **exactly-once effects**.

## Decision
| Layer | Mechanism |
|---|---|
| Kafka consumers | `processed_event(consumer, event_id)` inserted in the **same transaction** as the side effect (`libs/inbox-starter`) |
| Read model | version-guarded upsert (`WHERE stored.version < incoming.version`) - idempotent by construction |
| Public `POST /payments` | `Idempotency-Key` header: (customer, key) -> request hash + stored response; same key+same body replays, different body -> 422, concurrent -> 409, 5xx not stored |
| `POST /orders` | optional `Idempotency-Key`; order id = UUIDv3(customer, key) |
| Payment provider | key derived from the **order** (`order:<id>:charge`), never from a row id, so no retry path creates a second charge |
| Ledger | `UNIQUE external_ref` per order and entry kind |
| Compensation before the action | tombstones: release before reserve, refund before charge, reverse before capture leave a marker that makes the late original command be refused |

## Why Kafka transactions / EOS are not enough
`enable.idempotence` removes duplicates caused by producer retries; Kafka transactions give exactly-once for
*consume-from-Kafka, produce-to-Kafka* pipelines. Our side effects are Postgres rows, provider charges and e-mails,
outside Kafka's transaction. Hence: idempotent producer + outbox (no loss) + idempotent consumers (no double effect).

## Consequences
Every failure scenario has a test: duplicate delivery (`InboxRetryDlqIT`, `LedgerMessagingIT`), timeout-after-charge
(`IdempotencyKeyIT`, `PaymentSagaCommandsIT`), refund-before-charge tombstone, duplicate webhooks, crash after publish.
