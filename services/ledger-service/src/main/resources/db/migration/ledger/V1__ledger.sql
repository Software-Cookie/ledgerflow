-- Double-entry ledger. Money is BIGINT minor units, never floating point.

CREATE TABLE account (
    id            UUID PRIMARY KEY,
    code          VARCHAR(200) NOT NULL UNIQUE,
    name          VARCHAR(200) NOT NULL,
    type          VARCHAR(20)  NOT NULL CHECK (type IN ('ASSET', 'LIABILITY', 'REVENUE', 'CONTRA_REVENUE', 'EQUITY')),
    currency      CHAR(3)      NOT NULL,
    status        VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'FROZEN')),
    -- Materialized running totals, updated in the same transaction as the lines (atomic increments).
    -- balance_minor is expressed in the account's normal direction (debit-normal: debits - credits).
    balance_minor BIGINT       NOT NULL DEFAULT 0,
    debits_minor  BIGINT       NOT NULL DEFAULT 0 CHECK (debits_minor >= 0),
    credits_minor BIGINT       NOT NULL DEFAULT 0 CHECK (credits_minor >= 0),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE journal_entry (
    id                UUID PRIMARY KEY,
    -- Business idempotency key, e.g. order:<id>:capture. A retried command can never post twice.
    external_ref      VARCHAR(200) NOT NULL UNIQUE,
    order_id          UUID,
    kind              VARCHAR(20)  NOT NULL CHECK (kind IN ('CAPTURE', 'REFUND', 'REVERSAL')),
    -- A reversal points at what it reverses; UNIQUE means an entry can be reversed at most once.
    reverses_entry_id UUID UNIQUE REFERENCES journal_entry (id),
    currency          CHAR(3)      NOT NULL,
    description       TEXT         NOT NULL,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX journal_entry_order_idx ON journal_entry (order_id);

CREATE TABLE journal_line (
    id           BIGSERIAL PRIMARY KEY,
    entry_id     UUID        NOT NULL REFERENCES journal_entry (id),
    account_id   UUID        NOT NULL REFERENCES account (id),
    direction    VARCHAR(6)  NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    amount_minor BIGINT      NOT NULL CHECK (amount_minor > 0),
    currency     CHAR(3)     NOT NULL
);
CREATE INDEX journal_line_entry_idx ON journal_line (entry_id);
CREATE INDEX journal_line_account_idx ON journal_line (account_id, id);

-- Compensation arrived before the posting it compensates (messages crossed). The tombstone makes a late
-- CAPTURE for this order be rejected instead of applied.
CREATE TABLE ledger_tombstone (
    order_id   UUID PRIMARY KEY,
    reason     TEXT        NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- =====================================================================================
-- Invariant 1: every entry is balanced (>= 2 lines, sum(debits) = sum(credits), one currency).
-- A DEFERRED constraint trigger runs at COMMIT, after all lines of the entry were inserted.
-- =====================================================================================
CREATE FUNCTION ledger_check_entry_balanced(p_entry_id UUID) RETURNS VOID AS $$
DECLARE
    v_lines      INT;
    v_debits     BIGINT;
    v_credits    BIGINT;
    v_currencies INT;
    v_entry_cur  CHAR(3);
BEGIN
    SELECT currency INTO v_entry_cur FROM journal_entry WHERE id = p_entry_id;
    SELECT count(*),
           COALESCE(sum(amount_minor) FILTER (WHERE direction = 'DEBIT'), 0),
           COALESCE(sum(amount_minor) FILTER (WHERE direction = 'CREDIT'), 0),
           count(DISTINCT currency) FILTER (WHERE currency <> v_entry_cur)
      INTO v_lines, v_debits, v_credits, v_currencies
      FROM journal_line WHERE entry_id = p_entry_id;

    IF v_lines < 2 THEN
        RAISE EXCEPTION 'ledger invariant violated: entry % has % line(s), needs at least 2', p_entry_id, v_lines
            USING ERRCODE = 'check_violation';
    END IF;
    IF v_debits <> v_credits THEN
        RAISE EXCEPTION 'ledger invariant violated: entry % debits % <> credits %', p_entry_id, v_debits, v_credits
            USING ERRCODE = 'check_violation';
    END IF;
    IF v_currencies > 0 THEN
        RAISE EXCEPTION 'ledger invariant violated: entry % mixes currencies', p_entry_id
            USING ERRCODE = 'check_violation';
    END IF;
END;
$$ LANGUAGE plpgsql;

CREATE FUNCTION ledger_line_balanced_trigger() RETURNS TRIGGER AS $$
BEGIN
    PERFORM ledger_check_entry_balanced(NEW.entry_id);
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE FUNCTION ledger_entry_balanced_trigger() RETURNS TRIGGER AS $$
BEGIN
    PERFORM ledger_check_entry_balanced(NEW.id);
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE CONSTRAINT TRIGGER journal_line_balanced
    AFTER INSERT ON journal_line
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION ledger_line_balanced_trigger();

-- Catches an entry header committed with no lines at all.
CREATE CONSTRAINT TRIGGER journal_entry_balanced
    AFTER INSERT ON journal_entry
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION ledger_entry_balanced_trigger();

-- =====================================================================================
-- Invariant 2: the journal is append-only. Mistakes are fixed with reversing entries, never edits.
-- =====================================================================================
CREATE FUNCTION ledger_append_only() RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'ledger is append-only: % on % is not allowed (post a reversing entry instead)', TG_OP, TG_TABLE_NAME
        USING ERRCODE = 'insufficient_privilege';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER journal_entry_immutable BEFORE UPDATE OR DELETE ON journal_entry
    FOR EACH ROW EXECUTE FUNCTION ledger_append_only();
CREATE TRIGGER journal_line_immutable BEFORE UPDATE OR DELETE ON journal_line
    FOR EACH ROW EXECUTE FUNCTION ledger_append_only();
CREATE TRIGGER journal_entry_no_truncate BEFORE TRUNCATE ON journal_entry
    FOR EACH STATEMENT EXECUTE FUNCTION ledger_append_only();
CREATE TRIGGER journal_line_no_truncate BEFORE TRUNCATE ON journal_line
    FOR EACH STATEMENT EXECUTE FUNCTION ledger_append_only();

-- Reconciliation runs (the proof that the invariants held).
CREATE TABLE reconciliation_run (
    id             UUID PRIMARY KEY,
    started_at     TIMESTAMPTZ NOT NULL,
    finished_at    TIMESTAMPTZ NOT NULL,
    status         VARCHAR(20) NOT NULL CHECK (status IN ('OK', 'DISCREPANCIES', 'ERROR')),
    summary        TEXT        NOT NULL,
    discrepancies  TEXT        NOT NULL
);
CREATE INDEX reconciliation_run_started_idx ON reconciliation_run (started_at DESC);
