-- One row per notification to send. Written in the same transaction as the inbox row (exactly once), then
-- delivered by a separate sender (SMTP is not transactional, so it never runs inside a DB transaction).
CREATE TABLE notification (
    id          UUID PRIMARY KEY,
    event_id    UUID         NOT NULL UNIQUE,
    order_id    UUID         NOT NULL,
    customer_id VARCHAR(100) NOT NULL,
    recipient   VARCHAR(200) NOT NULL,
    subject     VARCHAR(300) NOT NULL,
    body        TEXT         NOT NULL,
    status      VARCHAR(10)  NOT NULL CHECK (status IN ('PENDING', 'SENDING', 'SENT', 'FAILED')),
    attempts    INT          NOT NULL DEFAULT 0,
    last_error  TEXT,
    claimed_at  TIMESTAMPTZ,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    sent_at     TIMESTAMPTZ
);
CREATE INDEX notification_pending_idx ON notification (created_at) WHERE status IN ('PENDING', 'SENDING');
CREATE INDEX notification_customer_idx ON notification (customer_id, created_at DESC);
