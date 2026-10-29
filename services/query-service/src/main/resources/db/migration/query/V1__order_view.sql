-- Read model, shaped for the query "orders of a customer, newest first". Denormalized on purpose: no joins.
CREATE TABLE order_view (
    order_id      UUID PRIMARY KEY,
    customer_id   VARCHAR(100) NOT NULL,
    merchant_id   VARCHAR(64)  NOT NULL,
    status        VARCHAR(20)  NOT NULL,
    reason        TEXT,
    amount_minor  BIGINT       NOT NULL,
    currency      VARCHAR(3)   NOT NULL,
    items         TEXT         NOT NULL,
    item_count    INT          NOT NULL,
    -- the aggregate version of the last applied event; older events are ignored (out-of-order safe)
    version       BIGINT       NOT NULL,
    last_event_id UUID         NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL,
    updated_at    TIMESTAMPTZ  NOT NULL
);
CREATE INDEX order_view_customer_idx ON order_view (customer_id, created_at DESC);

-- Every status change ever seen, keyed by (order, version): duplicates collapse, gaps fill in when late events arrive.
CREATE TABLE order_view_history (
    order_id    UUID        NOT NULL,
    version     BIGINT      NOT NULL,
    status      VARCHAR(20) NOT NULL,
    reason      TEXT,
    occurred_at TIMESTAMPTZ NOT NULL,
    event_id    UUID        NOT NULL,
    PRIMARY KEY (order_id, version)
);
