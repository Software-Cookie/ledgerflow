-- Our view of payments. One payment per order (UNIQUE order_id) makes "charge this order" idempotent.
CREATE TABLE payment (
    id                 UUID PRIMARY KEY,
    order_id           UUID         NOT NULL UNIQUE,
    saga_id            UUID,
    customer_id        VARCHAR(100) NOT NULL,
    amount_minor       BIGINT       NOT NULL CHECK (amount_minor >= 0),
    currency           VARCHAR(3)   NOT NULL,
    -- CANCELLED = tombstone: a refund arrived before any charge, so a late charge must be refused.
    status             VARCHAR(16)  NOT NULL CHECK (status IN ('PROCESSING', 'SUCCEEDED', 'FAILED', 'REFUNDED', 'CANCELLED')),
    source             VARCHAR(8)   NOT NULL CHECK (source IN ('ORDER', 'API')),
    provider_charge_id VARCHAR(64),
    failure_reason     TEXT,
    refunded_minor     BIGINT       NOT NULL DEFAULT 0 CHECK (refunded_minor >= 0),
    version            BIGINT       NOT NULL DEFAULT 0,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CHECK (refunded_minor <= amount_minor)
);
CREATE INDEX payment_status_idx ON payment (status, updated_at);
CREATE INDEX payment_charge_idx ON payment (provider_charge_id);

-- Idempotency-Key middleware for the public POST /payments API (Stripe-style).
CREATE TABLE idempotency_record (
    idem_key        VARCHAR(400) PRIMARY KEY,   -- "<customer>:<Idempotency-Key>" so tenants cannot collide
    request_hash    CHAR(64)     NOT NULL,       -- SHA-256 of method + path + body
    status          VARCHAR(16)  NOT NULL CHECK (status IN ('IN_PROGRESS', 'COMPLETED')),
    response_status INT,
    response_body   TEXT,
    content_type    VARCHAR(100),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idempotency_record_created_idx ON idempotency_record (created_at);

-- Webhook events already applied (replay / duplicate protection).
CREATE TABLE webhook_event (
    id          VARCHAR(100) PRIMARY KEY,
    type        VARCHAR(64)  NOT NULL,
    received_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    payload     TEXT         NOT NULL
);

-- ============================================================================================
-- The MOCK PAYMENT PROVIDER's own state. Conceptually this lives at the provider (Stripe, Adyen...), not in
-- our database; it shares the database only so the demo needs no extra service. It is written in separate
-- transactions (REQUIRES_NEW) so it survives our rollbacks, exactly like a real external system would.
-- ============================================================================================
CREATE TABLE provider_charge (
    id                VARCHAR(64)  PRIMARY KEY,           -- ch_...
    idempotency_key   VARCHAR(200) NOT NULL UNIQUE,       -- the provider dedupes on this
    order_ref         VARCHAR(100),                       -- metadata: lets reconciliation spot double charges
    customer_id       VARCHAR(100) NOT NULL,
    amount_minor      BIGINT       NOT NULL CHECK (amount_minor > 0),
    currency          VARCHAR(3)   NOT NULL,
    status            VARCHAR(16)  NOT NULL CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    final_status      VARCHAR(16)  NOT NULL CHECK (final_status IN ('SUCCEEDED', 'FAILED')),
    failure_reason    TEXT,
    refunded_minor    BIGINT       NOT NULL DEFAULT 0,
    settle_at         TIMESTAMPTZ  NOT NULL,
    webhooks_to_send  INT          NOT NULL DEFAULT 0,
    webhooks_sent     INT          NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX provider_charge_order_idx ON provider_charge (order_ref);
CREATE INDEX provider_charge_webhook_idx ON provider_charge (settle_at) WHERE webhooks_sent < webhooks_to_send;

CREATE TABLE provider_refund (
    id              VARCHAR(64)  PRIMARY KEY,             -- re_...
    idempotency_key VARCHAR(200) NOT NULL UNIQUE,
    charge_id       VARCHAR(64)  NOT NULL REFERENCES provider_charge (id),
    amount_minor    BIGINT       NOT NULL CHECK (amount_minor > 0),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
