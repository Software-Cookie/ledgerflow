# ADR-000: Saga orchestration (not choreography) and Redpanda as the event bus

* Status: Accepted
* Date: 2026-10-29

## Context

An order touches four services that each own their data: inventory (stock), payment (money at the provider),
ledger (books) and order (status). A single ACID transaction across four databases would need two-phase commit
(2PC/XA). 2PC blocks all participants while the coordinator is down, needs every resource to support XA (Kafka
does not), and couples availability of all services together. We need a long-running, failure-tolerant
business transaction instead: a **saga** - a sequence of local transactions, each with a compensating action.

There are two ways to coordinate a saga:

* **Choreography** - every service listens to the others' events and decides what to do next. No central
  component. The flow is implicit, spread across services.
* **Orchestration** - one component (the orchestrator) holds the saga state and tells each participant what to
  do with commands, reacting to their reply events.

We also need a Kafka-compatible broker that is free, runs in little memory on a single ARM VM, and has a
schema registry.

## Decision

1. **Orchestration**, with the orchestrator inside `order-service`, implemented from scratch as a persisted
   state machine (`saga_instance` table). Participants stay simple: they handle commands idempotently and
   publish a reply.
2. **Redpanda** as the broker: Kafka wire protocol (we use the standard Kafka clients and Spring Kafka), a
   built-in Confluent-compatible Schema Registry, and Redpanda Console, in a single C++ binary with no ZooKeeper
   or JVM.

## Why orchestration here

| Concern | Choreography | Orchestration (chosen) |
|---|---|---|
| Where is the flow defined? | Implicit, across N services | One `SagaDefinition` class |
| Adding a step | Touch several services, risk event loops | Add a step + participant handler |
| Timeouts and "what happens if nobody answers?" | Every service needs its own timers | One timeout scheduler over `saga_instance` |
| Compensation order | Hard to guarantee | Explicit reverse order |
| Debugging a stuck order | Correlate logs from all services | `GET /orders/{id}` shows saga state + step log |
| Coupling | Low runtime coupling | Orchestrator knows participants' commands |
| Single point of failure | None | The orchestrator, mitigated: its state is in Postgres, any replica can resume |

Payments have strict ordering (never charge before stock is reserved, never confirm before the ledger posts)
and need timeouts with compensation; orchestration makes those rules explicit and testable in one place.
We still use **choreography** where it fits: `query-service` and `notification-service` simply react to
`OrderStatusChanged` events; nobody orchestrates them.

## Why Redpanda (vs Apache Kafka, RabbitMQ, cloud queues)

* **Kafka API compatible**: code and knowledge transfer 1:1 to Apache Kafka / Confluent / MSK.
* **Small footprint**: runs with `--smp 1 --memory 1G` on the free Oracle VM; Kafka would need a JVM broker
  plus KRaft controller and more memory.
* **Schema Registry built in** (port 8081) - no extra service to run.
* RabbitMQ was rejected: no log retention/replay, weaker per-key ordering model, and the project goal is to
  learn the Kafka model (partitions, offsets, consumer groups) used in large payment systems.
* Managed cloud queues (SQS/PubSub) were rejected: not free at our usage profile and not portable.

## Consequences

* The orchestrator must be crash-safe: every state change and the command it emits are written in **one**
  local transaction (state row + outbox row). Tested by killing the JVM mid-saga.
* Participants must be idempotent and must tolerate commands arriving late or twice (tombstones).
* Eventual consistency: an order is `PENDING` for a short time. The API returns `202 Accepted` and the UI polls.
* Redpanda's single-broker deployment has no replication; acceptable for a demo, documented as a scaling step
  (3 brokers, replication factor 3, `min.insync.replicas=2`).
