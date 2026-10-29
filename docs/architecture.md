# LedgerFlow architecture

LedgerFlow is an event-driven payments platform. A customer places an order; four services must agree on the
outcome (stock, money, books) without a distributed transaction. The design goal is a set of *guarantees*:

| Guarantee | Mechanism |
|---|---|
| No lost events | Transactional outbox in every producer; relay retries until Kafka acks (`acks=all`, idempotent producer) |
| No double processing | Inbox table (`processed_event`) written in the same DB transaction as the side effect |
| No double charges | Deterministic provider idempotency key per order + `Idempotency-Key` on the public API + refund/charge tombstones |
| Ledger always balanced | Double-entry checked in code **and** by a deferred Postgres constraint trigger; entries immutable |
| No overselling | Optimistic locking (`@Version`) on stock rows, retried on conflict |
| Recovery from crashes | Saga state persisted; timeouts re-send idempotent commands; relay resumes from unsent rows |
| Proof | Reconciliation job cross-checks orders, payments, provider charges and the ledger |

## 1. System context

```mermaid
flowchart LR
    customer([Customer / Web console]) -->|HTTPS + JWT| gw[API Gateway]
    admin([Operator]) -->|HTTPS + JWT admin| gw
    psp[(Mock Payment Provider)] -->|signed webhooks| pay
    gw --> ord[order-service]
    gw --> inv[inventory-service]
    gw --> pay[payment-service]
    gw --> led[ledger-service]
    gw --> qry[query-service]
    gw --> ntf[notification-service]
    pay -->|charge / refund| psp
    ntf -->|SMTP| mail[(Mailpit)]
    subgraph bus[Redpanda - Kafka API]
      topics[[commands + events topics]]
    end
    ord <--> topics
    inv <--> topics
    pay <--> topics
    led <--> topics
    qry --> topics
    ntf --> topics
```

## 2. Services and data ownership

```mermaid
flowchart TB
    subgraph order-service
      O1[Orders API] --> O2[Saga orchestrator]
      O2 --> ODB[(orders DB: orders, saga_instance, saga_step_log, outbox, inbox)]
    end
    subgraph inventory-service
      I1[Reservation handler] --> IDB[(inventory DB: product @Version, reservation, outbox, inbox)]
    end
    subgraph payment-service
      P1[Payments API + Idempotency-Key] --> PDB[(payments DB: payment, idempotency_record, webhook_event, provider_charge, outbox, inbox)]
      P2[Webhook endpoint HMAC] --> PDB
    end
    subgraph ledger-service
      L1[Posting handler] --> LDB[(ledger DB: account, journal_entry, journal_line, reconciliation_run)]
      L2[Reconciliation job]
    end
    subgraph query-service
      Q1[Projector] --> QDB[(query DB: order_view, order_view_history)]
    end
    subgraph notification-service
      N1[Notifier] --> NDB[(notifications DB: notification, inbox)]
    end
```

Each service owns one database. Nobody reads another service's tables. Shared code lives only in `libs/`
(event contracts, outbox, inbox), never domain logic.

## 3. Topics

| Topic | Producer | Consumers | Key |
|---|---|---|---|
| `ledgerflow.inventory.commands` | order (saga) | inventory | orderId |
| `ledgerflow.inventory.events` | inventory | order | orderId |
| `ledgerflow.payment.commands` | order | payment | orderId |
| `ledgerflow.payment.events` | payment | order | orderId |
| `ledgerflow.ledger.commands` | order | ledger | orderId |
| `ledgerflow.ledger.events` | ledger | order | orderId |
| `ledgerflow.order.events` | order | query, notification | orderId |
| `ledgerflow.retry.<consumer>.<1-3>` | each consumer | itself | original key |
| `ledgerflow.dlq.<consumer>` | each consumer | itself (admin store) | original key |

Keying every message by `orderId` means all messages about one order land in one partition, so they are
consumed in the order they were produced.

## 4. Order saga (orchestration)

Forward steps: **ReserveStock → ChargePayment → PostLedger(CAPTURE) → ConfirmOrder (local)**.
Compensations run in reverse for completed (or possibly-completed) steps:
**ReverseLedger → RefundPayment → ReleaseStock**.

### 4.1 Happy path

```mermaid
sequenceDiagram
    autonumber
    participant C as Customer
    participant G as Gateway
    participant O as order-service (saga)
    participant K as Redpanda
    participant I as inventory
    participant P as payment
    participant L as ledger
    C->>G: POST /api/orders (JWT)
    G->>O: POST /orders (X-Customer-Id)
    O->>O: tx{ order PENDING, saga RESERVING_STOCK, outbox ReserveStock }
    O-->>C: 202 Accepted {orderId}
    O->>K: relay publishes ReserveStock
    K->>I: ReserveStock
    I->>I: tx{ inbox, decrement stock (@Version), outbox StockReserved }
    I->>K: StockReserved
    K->>O: StockReserved
    O->>O: tx{ inbox, order STOCK_RESERVED, saga CHARGING_PAYMENT, outbox ChargePayment }
    K->>P: ChargePayment
    P->>P: provider.charge(key=order:{id}:charge)
    P->>K: PaymentSucceeded
    K->>O: PaymentSucceeded
    O->>O: tx{ order PAID, saga POSTING_LEDGER, outbox PostLedgerEntry }
    K->>L: PostLedgerEntry(CAPTURE)
    L->>L: tx{ journal entry DR customer-funds / CR merchant / CR platform-fees }
    L->>K: LedgerEntryPosted
    K->>O: LedgerEntryPosted
    O->>O: tx{ order CONFIRMED, saga COMPLETED, outbox OrderStatusChanged }
```

### 4.2 Compensation (payment declined)

```mermaid
sequenceDiagram
    autonumber
    participant O as order-service (saga)
    participant I as inventory
    participant P as payment
    O->>I: ReserveStock
    I-->>O: StockReserved
    O->>P: ChargePayment
    P-->>O: PaymentFailed(card_declined)
    Note over O: saga -> COMPENSATING<br/>charge never succeeded: no refund needed
    O->>I: ReleaseStock
    I-->>O: StockReleased
    Note over O: saga COMPENSATED, order CANCELLED
```

### 4.3 Compensation after a timeout (the hard case)

If `PostLedgerEntry` gets no answer within the step timeout, the saga re-sends it (commands are idempotent).
After `maxAttempts` it compensates **including the timed-out step**, because the ledger might have posted and
only the reply was lost. Every compensation is safe to run against "nothing happened": it leaves a
*tombstone* so that a late original command is rejected instead of applied.

```mermaid
stateDiagram-v2
    [*] --> RESERVING_STOCK
    RESERVING_STOCK --> CHARGING_PAYMENT: StockReserved
    RESERVING_STOCK --> COMPENSATING: StockRejected / timeout
    CHARGING_PAYMENT --> POSTING_LEDGER: PaymentSucceeded
    CHARGING_PAYMENT --> COMPENSATING: PaymentFailed / timeout
    POSTING_LEDGER --> COMPLETED: LedgerEntryPosted
    POSTING_LEDGER --> COMPENSATING: LedgerEntryRejected / timeout
    COMPENSATING --> COMPENSATING: next compensation acked
    COMPENSATING --> COMPENSATED: all compensations acked
    COMPLETED --> [*]
    COMPENSATED --> [*]
```

Refunds of confirmed orders run a second saga: **RefundPayment → PostLedger(REFUND) → ReleaseStock (restock)**.

## 5. Transactional outbox and inbox

```mermaid
flowchart LR
    subgraph producer[Producer service]
      direction TB
      biz[Business change] --> tx1{{one local DB transaction}}
      tx1 --> t1[(business tables)]
      tx1 --> ob[(outbox_event)]
      relay[Outbox relay<br/>advisory-lock leader] -->|poll unsent, ordered by id| ob
    end
    relay -->|send key=aggregateId, wait for acks| kafka[[Redpanda]]
    relay -->|mark sent_at| ob
    kafka --> listener
    subgraph consumer[Consumer service]
      direction TB
      listener[Listener] --> tx2{{one local DB transaction}}
      tx2 --> ib[(processed_event PK consumer,event_id)]
      tx2 --> t2[(side effect tables)]
      listener -. failure .-> retry[[retry.1 / .2 / .3 then dlq]]
    end
```

* Crash **before** the relay publishes: the row is still unsent; the next relay run publishes it.
* Crash **after** publish but **before** `sent_at` is written: the event is published twice. The consumer's
  inbox insert conflicts on `(consumer, event_id)`, so the second copy is skipped. This is
  *at-least-once delivery + idempotent consumer = effectively-once processing*.

## 6. Deployment topology (k3s on Oracle Cloud Always Free)

```mermaid
flowchart TB
    internet((Internet)) -->|443| traefik[Traefik ingress<br/>cert-manager + Let's Encrypt<br/>ledgerflow.duckdns.org]
    subgraph vm[Oracle Ampere A1 VM - 4 OCPU / 24 GB - k3s single node]
      traefik --> web[web console]
      traefik --> gw[api-gateway HPA]
      traefik --> graf[Grafana]
      traefik --> jae[Jaeger UI]
      gw --> svcs[order / inventory / payment / ledger / query / notification]
      svcs --> pg[(Postgres StatefulSet<br/>local-path PV)]
      svcs --> rp[(Redpanda StatefulSet<br/>local-path PV)]
      gw --> rd[(Redis)]
      prom[Prometheus] --> svcs
      graf --> prom
    end
```

See `docs/adr/` for the reasoning behind each decision and `deploy/k3s/README.md` for exact commands.
