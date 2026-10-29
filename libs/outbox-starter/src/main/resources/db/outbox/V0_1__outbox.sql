-- Transactional outbox. A row is inserted in the SAME transaction as the business change, so the event exists
-- if and only if the change committed. The relay publishes unsent rows in id order and then sets sent_at.
CREATE TABLE outbox_event (
    id                BIGSERIAL PRIMARY KEY,
    event_id          UUID         NOT NULL UNIQUE,
    aggregate_type    VARCHAR(64)  NOT NULL,
    aggregate_id      VARCHAR(128) NOT NULL,
    aggregate_version BIGINT       NOT NULL,
    event_type        VARCHAR(128) NOT NULL,
    schema_version    INT          NOT NULL,
    topic             VARCHAR(255) NOT NULL,
    envelope          TEXT         NOT NULL,
    headers           TEXT         NOT NULL DEFAULT '{}',
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    sent_at           TIMESTAMPTZ,
    attempts          INT          NOT NULL DEFAULT 0,
    last_error        TEXT
);

-- Partial index: the relay only ever scans unsent rows, which stay few even when the table is large.
CREATE INDEX outbox_event_unsent_idx ON outbox_event (id) WHERE sent_at IS NULL;
CREATE INDEX outbox_event_sent_at_idx ON outbox_event (sent_at) WHERE sent_at IS NOT NULL;
