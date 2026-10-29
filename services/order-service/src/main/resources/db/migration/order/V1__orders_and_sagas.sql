CREATE TABLE orders (
    id             UUID PRIMARY KEY,
    customer_id    VARCHAR(100) NOT NULL,
    customer_email VARCHAR(200),
    merchant_id    VARCHAR(64)  NOT NULL,
    currency       VARCHAR(3)   NOT NULL,
    amount_minor   BIGINT       NOT NULL CHECK (amount_minor > 0),
    status         VARCHAR(20)  NOT NULL CHECK (status IN ('PENDING', 'STOCK_RESERVED', 'PAID', 'CONFIRMED', 'CANCELLED', 'REFUNDED')),
    status_reason  TEXT,
    -- aggregate version: +1 on every status change, carried by every OrderStatusChanged event
    version        BIGINT       NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL,
    updated_at     TIMESTAMPTZ  NOT NULL
);
CREATE INDEX orders_customer_idx ON orders (customer_id, created_at DESC);
CREATE INDEX orders_created_idx ON orders (created_at DESC);
CREATE INDEX orders_status_idx ON orders (status);

CREATE TABLE order_item (
    order_id         UUID        NOT NULL REFERENCES orders (id),
    line_no          INT         NOT NULL,
    sku              VARCHAR(64) NOT NULL,
    quantity         INT         NOT NULL CHECK (quantity > 0),
    unit_price_minor BIGINT      NOT NULL CHECK (unit_price_minor >= 0),
    PRIMARY KEY (order_id, line_no)
);

-- The saga state machine, persisted. If the JVM dies, the next one reads this and carries on.
CREATE TABLE saga_instance (
    id             UUID PRIMARY KEY,
    saga_type      VARCHAR(32)  NOT NULL,
    aggregate_id   VARCHAR(64)  NOT NULL,
    state          VARCHAR(16)  NOT NULL CHECK (state IN ('RUNNING', 'COMPENSATING', 'COMPLETED', 'COMPENSATED', 'FAILED')),
    step_index     INT          NOT NULL,
    step_name      VARCHAR(40)  NOT NULL,
    attempts       INT          NOT NULL,
    deadline_at    TIMESTAMPTZ,
    failure_reason TEXT,
    irreversible   BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at     TIMESTAMPTZ  NOT NULL,
    updated_at     TIMESTAMPTZ  NOT NULL,
    completed_at   TIMESTAMPTZ,
    UNIQUE (aggregate_id, saga_type)
);
-- The timeout scheduler only scans active sagas that have a deadline.
CREATE INDEX saga_instance_due_idx ON saga_instance (deadline_at) WHERE state IN ('RUNNING', 'COMPENSATING');

-- Human-readable timeline of every saga (shown in the web console).
CREATE TABLE saga_step_log (
    id         BIGSERIAL PRIMARY KEY,
    saga_id    UUID        NOT NULL REFERENCES saga_instance (id),
    step_name  VARCHAR(40) NOT NULL,
    action     VARCHAR(24) NOT NULL,
    detail     TEXT,
    created_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX saga_step_log_saga_idx ON saga_step_log (saga_id, id);
