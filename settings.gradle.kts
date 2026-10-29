rootProject.name = "ledgerflow"

include(
    "libs:common-events",
    "libs:outbox-starter",
    "libs:inbox-starter",
    "libs:observability",
    "libs:test-support",
    "services:api-gateway",
    "services:order-service",
    "services:inventory-service",
    "services:payment-service",
    "services:ledger-service",
    "services:notification-service",
    "services:query-service",
    "e2e",
)
