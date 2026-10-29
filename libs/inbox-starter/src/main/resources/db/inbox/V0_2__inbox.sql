-- Inbox: one row per (consumer, event) that was processed. Inserted in the SAME transaction as the side effect,
-- so "processed" and "side effect applied" can never disagree. A redelivered event hits the primary key and is
-- skipped. This turns at-least-once delivery into effectively-once processing.
CREATE TABLE processed_event (
    consumer     VARCHAR(100) NOT NULL,
    event_id     UUID         NOT NULL,
    event_type   VARCHAR(128) NOT NULL,
    processed_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, event_id)
);
CREATE INDEX processed_event_processed_at_idx ON processed_event (processed_at);

-- Dead letters: messages that failed every retry (or can never succeed). Stored for inspection and replay.
CREATE TABLE dead_letter (
    id             BIGSERIAL PRIMARY KEY,
    consumer       VARCHAR(100) NOT NULL,
    event_id       VARCHAR(64),
    event_type     VARCHAR(128),
    original_topic VARCHAR(255) NOT NULL,
    record_key     VARCHAR(255),
    payload        TEXT         NOT NULL,
    headers        TEXT         NOT NULL,
    error          TEXT,
    attempts       INT          NOT NULL,
    dlq_partition  INT          NOT NULL,
    dlq_offset     BIGINT       NOT NULL,
    failed_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    replayed_at    TIMESTAMPTZ,
    replay_count   INT          NOT NULL DEFAULT 0,
    UNIQUE (consumer, dlq_partition, dlq_offset)
);
CREATE INDEX dead_letter_open_idx ON dead_letter (failed_at) WHERE replayed_at IS NULL;
