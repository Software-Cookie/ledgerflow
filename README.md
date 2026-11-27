# LedgerFlow

LedgerFlow is a payments backend for online shops and marketplaces. A customer places an order, LedgerFlow reserves
the stock, charges the card, records the money in a double-entry ledger and confirms the order. If any step fails
along the way, it undoes the earlier steps in the right order: the card is refunded and the stock goes back on the
shelf.

The point of the project is what happens when things go wrong. Servers crash in the middle of a payment, the payment
provider times out after it has already taken the money, webhooks arrive twice, two customers try to buy the last
item at the same moment. LedgerFlow is built so that in all of these cases no order is lost, no customer is charged
twice, no item is oversold, and the books still balance to the cent.

## Who it is for

Merchants who sell through a shop or marketplace and need orders, payments and accounting to agree with each other
at all times.

Operations and finance teams who need to see where every order is, why one failed, and prove at the end of the day
that the money in the ledger matches what the payment provider actually charged.

Developers and reviewers who want a working, tested reference for how reliable payment flows are built with events
instead of one big database transaction.

## What you get

A web console with four areas. The shop lets a customer browse products and place an order. The orders page shows
each order moving through its steps live: stock reserved, card charged, ledger posted, confirmed, or the refund path
if something failed. The ledger page shows account balances and every entry behind them. The operations page is for
admins: order and saga statistics, dead letter queues with a replay button, merchant freeze, and switches that make
the simulated payment provider misbehave so you can watch the system recover.

A public API behind a gateway with login, JSON web tokens, role checks and rate limiting. Payments accept an
Idempotency-Key header, so a client that retries after a timeout never creates a second charge.

E-mail notifications to the customer when an order is confirmed or cancelled.

A reconciliation job that compares orders, payments, provider charges and the ledger every few minutes and reports any
difference.

Monitoring out of the box: Grafana dashboards, Prometheus alerts, and a Jaeger trace for every order that follows it
through all services.

## What it guarantees

No event is lost. Every service writes its outgoing messages to an outbox table in the same database transaction as
its own change, and a relay publishes them afterwards. A crash between the two cannot drop a message.

No message is processed twice. Each consumer records the message id in the same transaction as the work it does, so
a redelivered message is recognised and skipped.

No customer is charged twice. The charge key sent to the provider is derived from the order, the payment API honours
idempotency keys, and refunds leave a tombstone so a late retry cannot charge again.

The ledger always balances. Every entry must have equal debits and credits. This is checked in the code and again by
a constraint in PostgreSQL, so even a hand-written SQL insert that breaks the rule is refused. Entries are never edited
or deleted, only reversed.

Stock is never oversold. Reservations use optimistic locking and are all or nothing.

Crashes are survivable. Each order's progress is stored as a saga with timeouts, so after a restart every order picks
up where it stopped.

Each of these has an automated test. The end to end suite starts every service as a real process and kills some of
them with kill -9 while orders are flowing.

## Measured results

These numbers come from one laptop (12 cores, 16 GB, Windows 11 with Docker Desktop) running all seven services plus
PostgreSQL, Redpanda, Redis and Mailpit. Run them yourself with ./gradlew :e2e:e2eTest. Raw data is in
[docs/benchmarks](docs/benchmarks).

- At low load an order finishes all four steps in 273 ms at the median and 303 ms at p95.
- Under saturating load (400 orders from 32 clients) the system completes 18.8 orders per second end to end. The
  limit is lock contention on a few very popular products, not the services themselves.
- Chaos run: 200 orders while the provider declines 10 percent, loses 10 percent of its responses, settles 30
  percent later by webhook and sends duplicate webhooks, with the payment and ledger services killed mid run. All 200
  orders reached a final state, with zero double charges and zero reconciliation differences.
- 1000 concurrent orders for 100 units in stock: exactly 100 reserved, 900 rejected.
- Killing the order service with 30 orders in flight and restarting it: all 30 confirmed, none skipped or repeated.

These are laptop numbers. Capacity on your own hardware has to be measured there with loadtest/orders.js, against a staging copy and never against production.

## Try it on your machine

You need JDK 21, Docker Desktop, and Node 20 if you want to run the console in development mode.

On Windows (PowerShell):

```powershell
.\gradlew.bat bootJar
docker compose --profile apps up -d --build
start http://localhost:3000
```

On macOS or Linux:

```bash
./gradlew bootJar
docker compose --profile apps up -d --build
open http://localhost:3000
```

Sign in as alice with password "password" for a customer, or admin with password "admin" for the operations page.
These demo accounts exist only for local use and must be replaced before anyone else can reach the system.

Other local addresses:

- http://localhost:8080/api is the API gateway
- http://localhost:3001 is Grafana (admin / admin)
- http://localhost:16686 is Jaeger, one trace per order
- http://localhost:8088 is Redpanda Console, to look at topics and messages
- http://localhost:8025 is Mailpit, where the customer e-mails land

To run the tests: ./gradlew build runs unit and integration tests against real PostgreSQL and Redpanda containers.
./gradlew :e2e:e2eTest runs the whole system including the chaos run.

## Put it in production

The project ships with a Helm chart and a GitHub Actions release workflow. The cheapest setup is a single k3s node on
an Oracle Cloud Always Free VM with a free DuckDNS name and a Let's Encrypt certificate. The step by step instructions
for that setup are in [deploy/k3s/README.md](deploy/k3s/README.md). Before the site is public, replace the demo users
and run deploy/k3s/backup-postgres.sh every night.

Two things to know before you call it production. The payment provider in this repository is a simulator; connecting
a real provider such as Stripe is a code change, not a setting. And the default install runs on one node with one
database and one message broker, which is fine for a demo or a small pilot but is not highly available.

## How the code is organised

- libs holds shared code: event contracts and schemas, the Money type, the outbox and inbox starters, observability
  and test helpers.
- services holds the seven services: api-gateway, order-service (runs the saga), inventory-service,
  payment-service, ledger-service, notification-service and query-service (the read model the console uses).
- web is the React console.
- e2e holds the end to end and chaos tests.
- deploy holds the Dockerfile, the Helm chart, the k3s scripts, Grafana dashboards and local Prometheus config.
- loadtest, chaos and scripts hold the k6 load test, the Kubernetes chaos script and small helpers.
- docs holds the architecture notes, fourteen architecture decision records, benchmark data and console
  screenshots.

Built with Java 21, Spring Boot 3.5, Redpanda (Kafka compatible), PostgreSQL 16, Redis, React, OpenTelemetry,
Prometheus, Grafana and k3s.

## Further reading

- [Architecture](docs/architecture.md) explains the services, the order and refund flows, the outbox and inbox, and
  the deployment.
- [Decision records](docs/adr) explain why things were done this way: orchestration with Redpanda, outbox polling versus CDC, money as whole minor
  units, ledger rules, locking, event schemas, idempotency, retries, the read model, security, deployment and
  observability.
#   l e d g e r f l o w  
 