# ADR-013: Spring Boot 3.5 on Java 21 (not Spring Boot 4.0 yet)

* Status: Accepted · Date: 2026-10-29

## Context
The project brief specifies Spring Boot 3.x. Spring Boot 4.0 (Spring Framework 7, Jackson 3, modularised
auto-configuration, Spring Kafka 4) is available.

## Decision
Spring Boot **3.5.16** + Spring Cloud **2025.0.3** + Java 21 bytecode (`--release 21`; builds also on newer JDKs).
Testcontainers 1.21.4 (Docker Engine 29 compatible).

## Consequences
* Mature, well-documented APIs; everything in the brief is first-class (structured logging, Testcontainers support).
* Next step documented in the guide: migrate to Boot 4 (Jackson 3 package change `tools.jackson`, Spring Kafka 4,
  Gateway server modules) once the ecosystem used here has settled.
