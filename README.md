<div align="center">

<img src=".github/assets/banner.svg" alt="LedgerFlow: payments that never lose an event or charge anyone twice" width="100%">

<br>

[![CI](https://img.shields.io/github/actions/workflow/status/Software-Cookie/ledgerflow/ci.yml?branch=main&style=for-the-badge&label=CI&logo=githubactions&logoColor=white)](https://github.com/Software-Cookie/ledgerflow/actions/workflows/ci.yml)
![Java 21](https://img.shields.io/badge/Java_21-0f1218?style=for-the-badge&logo=openjdk&logoColor=white)
![Spring Boot 3.5](https://img.shields.io/badge/Spring_Boot_3.5-0f1218?style=for-the-badge&logo=springboot&logoColor=6DB33F)
![Kafka (Redpanda)](https://img.shields.io/badge/Kafka_(Redpanda)-0f1218?style=for-the-badge&logo=apachekafka&logoColor=white)
![PostgreSQL 16](https://img.shields.io/badge/PostgreSQL_16-0f1218?style=for-the-badge&logo=postgresql&logoColor=4169E1)
![k3s](https://img.shields.io/badge/k3s-0f1218?style=for-the-badge&logo=k3s&logoColor=FFC61C)

**[What it does](#what-ledgerflow-does) · [Guarantees](#what-it-guarantees) · [Results](#measured-results) · [Getting started](#getting-started) · [Tests](#running-the-tests) · [Deploy](#deploying-to-a-server)**

</div>

<br>

A payments backend for online shops that keeps orders, payments and accounting correct, even when servers crash in
the middle of a payment.

![An order moving through its steps in the LedgerFlow console](docs/images/console-order-confirmed.png)

## What LedgerFlow does

When a customer places an order, LedgerFlow does four things in order:

1. Reserves the stock.
2. Charges the card.
3. Records the payment in a double-entry ledger.
4. Confirms the order and e-mails the customer.

If any step fails, it undoes the earlier steps in reverse. The card is refunded, the stock goes back on the shelf,
and the customer is told why.

The hard part, and the reason this project exists, is failure in the middle of that flow. A server can crash halfway
through a payment. The payment provider can time out after it has already taken the money. A webhook can arrive
twice, or two customers can try to buy the last item at the same moment. In every one of these cases LedgerFlow loses
no order, charges no one twice, never oversells, and keeps the books balanced to the cent.

## Who it is for

Merchants and marketplaces that need orders, payments and accounting to always agree with each other.

Operations and finance teams who need to see where every order is, find out why one failed, and prove at the end of
the day that the ledger matches what the payment provider actually charged.

Developers who want a working, tested example of reliable payment flows built with events, without one large
database transaction holding everything together.

## Features

### Web console

- Shop: customers browse products and place orders.
- Orders: each order shows its progress live, step by step, including the refund path when something fails.
- Ledger: account balances and every entry behind them.
- Operations (admins only): order statistics, failed messages with a replay button, freezing a merchant, and
  controls that make the simulated payment provider misbehave so you can watch the system recover.

![The operations page](docs/images/console-operations.png)

### API

- One entry point through an API gateway with login, tokens, role checks and rate limiting.
- Payments accept an Idempotency-Key header, so a client that retries after a timeout never creates a second charge.

### Notifications

- An e-mail to the customer when an order is confirmed or cancelled.

### Reconciliation

- Every few minutes, a background job compares orders, payments, provider charges and the ledger, and reports any
  difference.

### Monitoring

- Grafana dashboards and Prometheus alerts.
- A Jaeger trace for every order, following it through all services.

## What it guarantees

### No lost messages

Each service saves its outgoing messages in the same database transaction as its own change, and sends them
afterwards. A crash between the two cannot drop a message.

### No duplicate processing

Each service records which messages it has already handled, in the same transaction as the work itself. A message
delivered twice is recognised and skipped.

### No double charges

The charge sent to the provider carries a key derived from the order, so a retry is recognised as the same charge.
Refunded payments are marked so that a late retry cannot charge them again.

### A ledger that always balances

Every entry must have equal debits and credits. The code checks this, and so does the database, so even a manual SQL
insert that breaks the rule is refused. Entries are never edited or deleted, only reversed.

### No overselling

Stock reservations are all or nothing and are protected against two orders taking the same item.

### Recovery after a crash

Each order's progress is saved as it goes. After a restart, every order picks up exactly where it stopped.

Each of these guarantees has an automated test. The end to end tests run every service as a real process and kill
some of them while orders are flowing.

## Measured results

Measured on one laptop (12 cores, 16 GB RAM, Windows 11 with Docker Desktop) running every service and its
databases. Raw data is in [docs/benchmarks](docs/benchmarks).

| Test | Result |
|---|---|
| One order at a time | finished in 273 ms (median), 303 ms (95th percentile) |
| Heavy load, 400 orders from 32 clients | 18.8 orders per second, all steps included |
| 200 orders with an unreliable payment provider and services killed mid run | all 200 finished, 0 double charges, 0 accounting differences |
| 1000 orders at once for 100 items in stock | exactly 100 sold, 900 turned away |
| Service killed with 30 orders in progress, then restarted | all 30 completed, none skipped or repeated |

These are laptop numbers. To find the capacity of your own server, run the load test in
[loadtest/orders.js](loadtest/orders.js) against a test copy, never against the live system.

## Getting started

### What you need

- JDK 21
- Docker Desktop
- Node 20, only if you want to work on the web console

### Get the code

```bash
git clone https://github.com/Software-Cookie/ledgerflow.git
cd ledgerflow
```

### Start everything

Windows (PowerShell):

```powershell
.\gradlew.bat bootJar
docker compose --profile apps up -d --build
start http://localhost:3000
```

macOS or Linux:

```bash
./gradlew bootJar
docker compose --profile apps up -d --build
open http://localhost:3000
```

### Sign in

- Customer: alice / password
- Admin: admin / admin

These demo accounts are for local use only. Replace them before anyone else can reach the system.

### Local addresses

| Address | What it is |
|---|---|
| http://localhost:3000 | Web console |
| http://localhost:8080/api | API gateway |
| http://localhost:3001 | Grafana (admin / admin) |
| http://localhost:16686 | Jaeger, one trace per order |
| http://localhost:8088 | Redpanda Console, to inspect messages |
| http://localhost:8025 | Mailpit, where customer e-mails arrive |

## Running the tests

Unit and integration tests, against real PostgreSQL and Redpanda containers:

```bash
./gradlew build
```

The whole system end to end, including the crash tests:

```bash
./gradlew :e2e:e2eTest
```

## Deploying to a server

The project includes a Helm chart and a GitHub Actions workflow that builds and releases the images. The cheapest
setup is a single k3s node on an Oracle Cloud Always Free VM, with a free DuckDNS domain and a Let's Encrypt
certificate.

Step by step instructions are in [deploy/k3s/README.md](deploy/k3s/README.md).

## Before you go live

- Replace the demo users.
- Schedule [deploy/k3s/backup-postgres.sh](deploy/k3s/backup-postgres.sh) to back up the database every night, and
  copy the backups off the server.
- Connect a real payment provider. The one included here is a simulator, and swapping it for a provider such as
  Stripe needs a code change, not just a setting.
- Plan for downtime. The default install runs on one server with one database and one message broker. That is fine
  for a demo or a small pilot, but if the server goes down, the system is unavailable until it comes back.

## Project structure

| Folder | Contents |
|---|---|
| services | The seven services: api-gateway, order-service, inventory-service, payment-service, ledger-service, notification-service, query-service |
| libs | Shared code: event contracts, the Money type, messaging and monitoring helpers |
| web | The React web console |
| e2e | End to end and crash tests |
| deploy | Dockerfile, Helm chart, k3s scripts, Grafana dashboards, Prometheus config |
| loadtest | The k6 load test |
| chaos | A script that kills services on a live cluster to test recovery |
| docs | Architecture notes, design decisions, benchmark data, screenshots |

## Technology

Java 21, Spring Boot 3.5, Redpanda (Kafka compatible), PostgreSQL 16, Redis, React, OpenTelemetry, Prometheus,
Grafana and k3s.

## Further reading

- [Architecture](docs/architecture.md): the services, the order and refund flows, and how messages are delivered
  reliably.
- [Design decisions](docs/adr): fourteen short records explaining why the system is built the way it is.


<div align="center">
<br>
<img src=".github/assets/footer.svg" width="100%" alt="">
<sub>Built by <a href="https://github.com/Software-Cookie">Sivaprasad Pearlapaati</a> · <a href="https://sivaprasad.live">sivaprasad.live</a></sub>
</div>
