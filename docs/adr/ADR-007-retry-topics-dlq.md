# ADR-007: Delayed retry topics (1 s, 10 s, 60 s) and a dead letter queue, built by hand

* Status: Accepted · Date: 2026-10-29

## Context
A failing message retried in place blocks its partition: every order behind it waits (head-of-line blocking).
Some failures are transient (dependency down), some permanent (malformed message, bug).

## Decision
* Per consumer: `ledgerflow.retry.<consumer>.1|2|3` and `ledgerflow.dlq.<consumer>`.
* Failure on the main topic -> forward to retry.1 with `lf-due-at`, `lf-attempt`, `lf-original-topic`,
  `lf-last-error` headers (trace headers kept); retry.n consumers wait with `Acknowledgment.nack(sleep)` - which seeks
  and pauses without blocking the poll loop - then reprocess; after level 3 -> DLQ.
* Malformed / `NonRetryableEventException` go straight to the DLQ.
* One container per retry level, so a 60 s wait never delays the 1 s level.
* Forwarding is synchronous; the original offset is committed only after the forward is durable. If Kafka itself is
  down, the container's error handler retries the same record every second forever - never skip = never lose.
* Lost optimistic-lock races are retried in-process first (ADR-004) - they are not failures.
* DLQ messages are stored in `dead_letter` and exposed at `/admin/dlq` (list, inspect, replay via retry.1).

## Alternatives
Spring Kafka's `@RetryableTopic` does the same with less code; the project builds it explicitly to learn the
mechanics. Blocking retries with `DefaultErrorHandler` are simpler but cause head-of-line blocking.

## Consequences
Messages for the same key can be processed out of order while one sits in a retry topic. The saga tolerates it
(stale replies are ignored; tombstones handle crossed commands); the read model tolerates it (versions).
