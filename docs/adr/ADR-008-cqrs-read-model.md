# ADR-008: CQRS read model fed by events, ordered by aggregate version

* Status: Accepted · Date: 2026-10-29

## Context
"My orders" must be fast and must not load order-service (the write side running sagas). Events can arrive late,
twice, or out of order (retry topics, re-published outbox rows).

## Decision
* order-service publishes `OrderStatusChanged` with the **full order snapshot** (event-carried state transfer) and
  the aggregate `version` (+1 per transition).
* query-service upserts `order_view` only `WHERE order_view.version < EXCLUDED.version`, and inserts history keyed by
  `(order_id, version)` with `ON CONFLICT DO NOTHING`. Any delivery order converges to the newest state.
* Customers read from query-service (`/customers/{id}/orders`); the order detail page reads the write side for the
  live saga timeline. The UI says which is which.

## Consequences
* Eventual consistency: a just-placed order can take a few ms to appear in "My orders". Accepted and visible.
* The read model can be rebuilt any time by replaying `ledgerflow.order.events` from the beginning (retention
  permitting) - the classic CQRS benefit.
* `OrderProjectionIT` delivers v4, v1, v3, v2 and duplicates and asserts the final state and complete history.
