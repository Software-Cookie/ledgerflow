CREATE TABLE product (
    sku          VARCHAR(64)  PRIMARY KEY,
    name         VARCHAR(200) NOT NULL,
    description  TEXT         NOT NULL DEFAULT '',
    merchant_id  VARCHAR(64)  NOT NULL,
    price_minor  BIGINT       NOT NULL CHECK (price_minor >= 0),
    currency     VARCHAR(3)   NOT NULL,
    -- CHECK constraints are the last line of defence against overselling, below the optimistic lock.
    available    INT          NOT NULL CHECK (available >= 0),
    allocated    INT          NOT NULL DEFAULT 0 CHECK (allocated >= 0),
    -- Optimistic locking: every update does "... WHERE version = :read_version" and bumps it.
    -- A concurrent writer that read the same version updates 0 rows and must retry.
    version      BIGINT       NOT NULL DEFAULT 0,
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE reservation (
    order_id   UUID PRIMARY KEY,
    saga_id    UUID,
    status     VARCHAR(16) NOT NULL CHECK (status IN ('RESERVED', 'RELEASED', 'REJECTED')),
    reason     TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE reservation_line (
    order_id UUID        NOT NULL REFERENCES reservation (order_id),
    sku      VARCHAR(64) NOT NULL,
    quantity INT         NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (order_id, sku)
);
