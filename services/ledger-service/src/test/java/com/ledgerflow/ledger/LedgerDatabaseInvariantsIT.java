package com.ledgerflow.ledger;

import com.ledgerflow.ledger.application.LedgerService;
import com.ledgerflow.ledger.application.PostingResult;
import com.ledgerflow.ledger.persistence.LedgerRepository;
import com.ledgerflow.money.Money;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Defence in depth: even if application code had a bug (or someone runs SQL by hand), Postgres itself refuses an
 * unbalanced or edited ledger.
 */
class LedgerDatabaseInvariantsIT extends LedgerTestBase {

    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager txManager;
    @Autowired LedgerService ledger;
    @Autowired LedgerRepository repo;

    @Test
    void unbalancedEntryIsRejectedAtCommit() {
        UUID a = account("t-a-" + UUID.randomUUID());
        UUID b = account("t-b-" + UUID.randomUUID());
        UUID entry = UUID.randomUUID();
        assertThatThrownBy(() -> tx().executeWithoutResult(s -> {
            insertEntry(entry);
            insertLine(entry, a, "DEBIT", 100);
            insertLine(entry, b, "CREDIT", 90);
        })).isInstanceOf(DataAccessException.class).hasStackTraceContaining("debits 100 <> credits 90");
        assertThat(count("SELECT count(*) FROM journal_entry WHERE id = ?", entry)).isZero();
    }

    @Test
    void entryWithOneLineOrNoLinesIsRejected() {
        UUID a = account("t-c-" + UUID.randomUUID());
        assertThatThrownBy(() -> tx().executeWithoutResult(s -> {
            UUID entry = UUID.randomUUID();
            insertEntry(entry);
            insertLine(entry, a, "DEBIT", 100);
        })).hasStackTraceContaining("needs at least 2");
        assertThatThrownBy(() -> tx().executeWithoutResult(s -> insertEntry(UUID.randomUUID())))
                .hasStackTraceContaining("needs at least 2");
    }

    @Test
    void balancedEntryWrittenByHandCommits() {
        UUID a = account("t-d-" + UUID.randomUUID());
        UUID b = account("t-e-" + UUID.randomUUID());
        UUID entry = UUID.randomUUID();
        tx().executeWithoutResult(s -> {
            insertEntry(entry);
            insertLine(entry, a, "DEBIT", 100);
            insertLine(entry, b, "CREDIT", 60);
            insertLine(entry, b, "CREDIT", 40);
        });
        assertThat(count("SELECT count(*) FROM journal_line WHERE entry_id = ?", entry)).isEqualTo(3);
    }

    @Test
    void journalIsAppendOnly() {
        UUID order = UUID.randomUUID();
        PostingResult.Posted posted = (PostingResult.Posted) ledger.postCapture(order, "immutable", Money.of(1_000, "USD"));
        UUID entry = posted.entryId();

        assertThatThrownBy(() -> jdbc.update("UPDATE journal_line SET amount_minor = 1 WHERE entry_id = ?", entry))
                .hasStackTraceContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM journal_line WHERE entry_id = ?", entry))
                .hasStackTraceContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("UPDATE journal_entry SET description = 'edited' WHERE id = ?", entry))
                .hasStackTraceContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM journal_entry WHERE id = ?", entry))
                .hasStackTraceContaining("append-only");
        assertThatThrownBy(() -> jdbc.execute("TRUNCATE journal_line CASCADE")).hasStackTraceContaining("append-only");
        assertThat(repo.postingLines(entry)).hasSize(3);
    }

    @Test
    void anEntryCanBeReversedAtMostOnce() {
        UUID order = UUID.randomUUID();
        ledger.postCapture(order, "once", Money.of(300, "USD"));
        PostingResult.Reversed reversed = (PostingResult.Reversed) ledger.reverseCapture(order, "test");
        UUID capture = repo.findEntry("order:" + order + ":capture").orElseThrow().id();
        // a second reversal row pointing at the same capture violates the UNIQUE constraint
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO journal_entry (id, external_ref, order_id, kind, reverses_entry_id, currency, description)
                VALUES (?, ?, ?, 'REVERSAL', ?, 'USD', 'dup')""", UUID.randomUUID(), "dup-" + order, order, capture))
                .isInstanceOf(DataAccessException.class);
        assertThat(reversed.reversalEntryId()).isNotNull();
    }

    private TransactionTemplate tx() {
        return new TransactionTemplate(txManager);
    }

    private UUID account(String code) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO account (id, code, name, type, currency) VALUES (?, ?, ?, 'ASSET', 'USD')", id, code, code);
        return id;
    }

    private void insertEntry(UUID id) {
        jdbc.update("INSERT INTO journal_entry (id, external_ref, kind, currency, description) VALUES (?, ?, 'CAPTURE', 'USD', 'manual')",
                id, "manual:" + id);
    }

    private void insertLine(UUID entry, UUID account, String direction, long amount) {
        jdbc.update("INSERT INTO journal_line (entry_id, account_id, direction, amount_minor, currency) VALUES (?, ?, ?, ?, 'USD')",
                entry, account, direction, amount);
    }

    private long count(String sql, Object... args) {
        Long n = jdbc.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }
}
