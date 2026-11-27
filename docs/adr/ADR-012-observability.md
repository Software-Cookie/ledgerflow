# ADR-012: OpenTelemetry Java agent, trace context carried through the outbox

* Status: Accepted · Date: 2026-10-29

## Decision
* The OTel Java agent (attached in the image) instruments HTTP, JDBC and Kafka; spans export over OTLP to Jaeger.
* The outbox breaks the automatic chain (publish happens later, on the relay thread). The publisher stores the current
  `traceparent` with the row; the relay restores it while sending (`libs/observability/TraceContext`), so the agent's
  producer span becomes a child of the original request. Result: one trace from `POST /api/orders` through every
  service and back.
* Micrometer + Prometheus for metrics; custom business metrics: saga duration and outcomes, compensations, timeouts,
  outbox pending/lag, consumer lag (Kafka client metrics), retries, DLQ size, duplicates skipped, optimistic conflicts,
  reconciliation discrepancies. Alert rules in `deploy/local/prometheus/alerts.yml` alert on money-relevant symptoms.
* Structured JSON logs (Spring Boot ECS format); the agent injects `trace_id`/`span_id` into the MDC.

## Alternatives
Micrometer Tracing (no agent, code-level). The agent was chosen to keep services free of tracing code and to get
JDBC/Kafka spans for free; the manual `TraceContext` is the only tracing code in the repo, exactly where the
automatic propagation cannot work.
