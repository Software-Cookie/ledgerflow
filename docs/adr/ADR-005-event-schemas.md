# ADR-005: JSON Schema contracts, Redpanda Schema Registry, backward-compatible evolution

* Status: Accepted · Date: 2026-10-29

## Context
Producers and consumers deploy independently. A producer that renames or retypes a field breaks consumers it does
not even know about.

## Decision
* Every message has a JSON Schema (`libs/common-events/src/main/resources/schemas/<Type>.v<N>.json`) and an entry in
  `EventCatalog` (type -> topic -> schema version). Producers look up the topic by payload class.
* The outbox validates every payload against its schema **before** writing it (a bad event never leaves the service).
* At startup, producers register all schemas in Redpanda's Schema Registry with `BACKWARD` compatibility and
  **refuse to start** if a schema is incompatible.
* Evolution rules: add optional fields only; never remove/rename/retype; consumers ignore unknown fields
  (`FAIL_ON_UNKNOWN_PROPERTIES=false`) and default missing ones. `OrderStatusChanged` v2 adds optional
  `customerEmail` (used by notification-service, ignored by query-service).

## A finding worth knowing
Redpanda (like Confluent) treats a new **required** property as BACKWARD compatible under an open content model.
Our own contract test (`SchemaEvolutionTest`) closes the gap: data written with vN must validate against vN+1.
The registry *does* reject type changes (`SchemaRegistryCompatibilityIT`).

## Alternatives
Avro (compact, strong evolution rules, needs generated classes and a serializer) and Protobuf (same, plus gRPC
synergy). JSON keeps messages human-readable in Redpanda Console, which matters for learning and debugging.
