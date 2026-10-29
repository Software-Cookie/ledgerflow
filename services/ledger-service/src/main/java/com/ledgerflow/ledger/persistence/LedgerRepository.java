package com.ledgerflow.ledger.persistence;

import com.ledgerflow.ledger.domain.AccountRef;
import com.ledgerflow.ledger.domain.AccountType;
import com.ledgerflow.ledger.domain.Direction;
import com.ledgerflow.ledger.domain.EntryKind;
import com.ledgerflow.ledger.domain.JournalEntryDraft;
import com.ledgerflow.ledger.domain.PostingLine;
import com.ledgerflow.money.Money;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/** All ledger SQL in one place. Plain JDBC on purpose: every statement that moves money is visible. */
@Repository
public class LedgerRepository {

    public record AccountRow(UUID id, String code, String name, AccountType type, String currency, String status,
                             long balanceMinor, long debitsMinor, long creditsMinor, Instant updatedAt) {
        public AccountRef ref() {
            return new AccountRef(code, name, type, currency);
        }
    }

    public record EntryRow(UUID id, String externalRef, UUID orderId, EntryKind kind, UUID reversesEntryId,
                           String currency, String description, Instant createdAt) {
    }

    public record LineRow(long id, UUID entryId, String accountCode, Direction direction, long amountMinor,
                          String currency) {
    }

    private final JdbcTemplate jdbc;

    public LedgerRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ------------------------------------------------------------------ accounts

    /** Creates the account if it does not exist (race-safe) and returns it. */
    public AccountRow ensureAccount(AccountRef ref) {
        jdbc.update("""
                INSERT INTO account (id, code, name, type, currency) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (code) DO NOTHING""", UUID.randomUUID(), ref.code(), ref.name(), ref.type().name(), ref.currency());
        return findAccount(ref.code()).orElseThrow();
    }

    public Optional<AccountRow> findAccount(String code) {
        return jdbc.query("SELECT * FROM account WHERE code = ?", ACCOUNT, code).stream().findFirst();
    }

    public List<AccountRow> accounts() {
        return jdbc.query("SELECT * FROM account ORDER BY currency, type, code", ACCOUNT);
    }

    public int setStatus(String code, String status) {
        return jdbc.update("UPDATE account SET status = ?, updated_at = now() WHERE code = ?", status, code);
    }

    /**
     * Applies the running-total deltas with atomic increments ({@code balance = balance + ?}), so concurrent
     * postings to the same hot account never lose an update. Accounts are updated in id order: two transactions
     * touching the same accounts always lock them in the same order, so they cannot deadlock.
     */
    public void applyBalances(Map<UUID, long[]> deltasByAccount) {
        TreeMap<UUID, long[]> ordered = new TreeMap<>(Comparator.comparing(UUID::toString));
        ordered.putAll(deltasByAccount);
        for (Map.Entry<UUID, long[]> e : ordered.entrySet()) {
            long[] d = e.getValue(); // [balanceDelta, debits, credits]
            jdbc.update("""
                    UPDATE account SET balance_minor = balance_minor + ?, debits_minor = debits_minor + ?,
                                       credits_minor = credits_minor + ?, updated_at = now()
                    WHERE id = ?""", d[0], d[1], d[2], e.getKey());
        }
    }

    // ------------------------------------------------------------------ entries

    public Optional<EntryRow> findEntry(String externalRef) {
        return jdbc.query("SELECT * FROM journal_entry WHERE external_ref = ?", ENTRY, externalRef).stream().findFirst();
    }

    public Optional<EntryRow> findReversalOf(UUID entryId) {
        return jdbc.query("SELECT * FROM journal_entry WHERE reverses_entry_id = ?", ENTRY, entryId).stream().findFirst();
    }

    /** Inserts the entry header. Returns empty if an entry with the same external ref already exists. */
    public Optional<UUID> insertEntry(JournalEntryDraft draft, UUID reversesEntryId) {
        UUID id = UUID.randomUUID();
        List<UUID> inserted = jdbc.query("""
                        INSERT INTO journal_entry (id, external_ref, order_id, kind, reverses_entry_id, currency, description)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT (external_ref) DO NOTHING RETURNING id""",
                (rs, i) -> rs.getObject(1, UUID.class),
                id, draft.externalRef(), draft.orderId(), draft.kind().name(), reversesEntryId, draft.currency(), draft.description());
        return inserted.stream().findFirst();
    }

    public void insertLines(UUID entryId, List<PostingLine> lines, Map<String, UUID> accountIds) {
        jdbc.batchUpdate("INSERT INTO journal_line (entry_id, account_id, direction, amount_minor, currency) VALUES (?, ?, ?, ?, ?)",
                lines, lines.size(), (ps, line) -> {
                    ps.setObject(1, entryId);
                    ps.setObject(2, accountIds.get(line.account().code()));
                    ps.setString(3, line.direction().name());
                    ps.setLong(4, line.amount().amountMinor());
                    ps.setString(5, line.amount().currency());
                });
    }

    public List<PostingLine> postingLines(UUID entryId) {
        return jdbc.query("""
                SELECT a.code, a.name, a.type, a.currency, l.direction, l.amount_minor
                FROM journal_line l JOIN account a ON a.id = l.account_id
                WHERE l.entry_id = ? ORDER BY l.id""", (rs, i) -> new PostingLine(
                new AccountRef(rs.getString("code"), rs.getString("name"), AccountType.valueOf(rs.getString("type")), rs.getString("currency")),
                Direction.valueOf(rs.getString("direction")),
                Money.of(rs.getLong("amount_minor"), rs.getString("currency"))), entryId);
    }

    public List<EntryRow> entries(UUID orderId, int limit) {
        if (orderId != null) {
            return jdbc.query("SELECT * FROM journal_entry WHERE order_id = ? ORDER BY created_at, id LIMIT ?", ENTRY, orderId, limit);
        }
        return jdbc.query("SELECT * FROM journal_entry ORDER BY created_at DESC, id LIMIT ?", ENTRY, limit);
    }

    public Map<UUID, List<LineRow>> linesFor(List<UUID> entryIds) {
        Map<UUID, List<LineRow>> result = new HashMap<>();
        if (entryIds.isEmpty()) {
            return result;
        }
        String in = String.join(",", java.util.Collections.nCopies(entryIds.size(), "?"));
        jdbc.query("SELECT l.*, a.code FROM journal_line l JOIN account a ON a.id = l.account_id WHERE l.entry_id IN (" + in + ") ORDER BY l.id",
                rs -> {
                    LineRow row = new LineRow(rs.getLong("id"), rs.getObject("entry_id", UUID.class), rs.getString("code"),
                            Direction.valueOf(rs.getString("direction")), rs.getLong("amount_minor"), rs.getString("currency"));
                    result.computeIfAbsent(row.entryId(), k -> new ArrayList<>()).add(row);
                }, entryIds.toArray());
        return result;
    }

    public List<LineRow> statement(String accountCode, int limit) {
        return jdbc.query("""
                SELECT l.*, a.code FROM journal_line l JOIN account a ON a.id = l.account_id
                WHERE a.code = ? ORDER BY l.id DESC LIMIT ?""", (rs, i) -> new LineRow(rs.getLong("id"),
                rs.getObject("entry_id", UUID.class), rs.getString("code"), Direction.valueOf(rs.getString("direction")),
                rs.getLong("amount_minor"), rs.getString("currency")), accountCode, limit);
    }

    /**
     * Serializes all postings for one order (capture vs. a concurrent compensation) for the rest of the
     * transaction. Different orders never block each other.
     */
    public void lockOrder(UUID orderId) {
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?, 42))", Object.class, orderId.toString());
    }

    // ------------------------------------------------------------------ tombstones

    public void insertTombstone(UUID orderId, String reason) {
        jdbc.update("INSERT INTO ledger_tombstone (order_id, reason) VALUES (?, ?) ON CONFLICT (order_id) DO NOTHING", orderId, reason);
    }

    public boolean hasTombstone(UUID orderId) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM ledger_tombstone WHERE order_id = ?", Integer.class, orderId);
        return n != null && n > 0;
    }

    // ------------------------------------------------------------------ reconciliation queries

    /** Entries whose lines are not balanced (should always be empty - the trigger forbids it). */
    public List<UUID> unbalancedEntries() {
        return jdbc.query("""
                SELECT e.id FROM journal_entry e LEFT JOIN journal_line l ON l.entry_id = e.id
                GROUP BY e.id
                HAVING count(l.id) < 2
                    OR COALESCE(sum(l.amount_minor) FILTER (WHERE l.direction = 'DEBIT'), 0)
                    <> COALESCE(sum(l.amount_minor) FILTER (WHERE l.direction = 'CREDIT'), 0)""",
                (rs, i) -> rs.getObject(1, UUID.class));
    }

    public record BalanceDrift(String code, long storedDebits, long storedCredits, long storedBalance,
                               long lineDebits, long lineCredits, long expectedBalance) {
    }

    /** Accounts whose materialized totals disagree with the sum of their lines. */
    public List<BalanceDrift> balanceDrift() {
        return jdbc.query("""
                SELECT a.code, a.type, a.debits_minor, a.credits_minor, a.balance_minor,
                       COALESCE(sum(l.amount_minor) FILTER (WHERE l.direction = 'DEBIT'), 0)  AS line_debits,
                       COALESCE(sum(l.amount_minor) FILTER (WHERE l.direction = 'CREDIT'), 0) AS line_credits
                FROM account a LEFT JOIN journal_line l ON l.account_id = a.id
                GROUP BY a.id""", (rs, i) -> {
            AccountType type = AccountType.valueOf(rs.getString("type"));
            long d = rs.getLong("line_debits");
            long c = rs.getLong("line_credits");
            long expected = type.normalSide() == Direction.DEBIT ? d - c : c - d;
            return new BalanceDrift(rs.getString("code"), rs.getLong("debits_minor"), rs.getLong("credits_minor"),
                    rs.getLong("balance_minor"), d, c, expected);
        }).stream().filter(b -> b.storedDebits() != b.lineDebits() || b.storedCredits() != b.lineCredits()
                || b.storedBalance() != b.expectedBalance()).toList();
    }

    public record TrialBalance(String currency, long debits, long credits) {
        public boolean balanced() {
            return debits == credits;
        }
    }

    public List<TrialBalance> trialBalance() {
        return jdbc.query("""
                SELECT currency,
                       COALESCE(sum(amount_minor) FILTER (WHERE direction = 'DEBIT'), 0)  AS debits,
                       COALESCE(sum(amount_minor) FILTER (WHERE direction = 'CREDIT'), 0) AS credits
                FROM journal_line GROUP BY currency ORDER BY currency""",
                (rs, i) -> new TrialBalance(rs.getString("currency"), rs.getLong("debits"), rs.getLong("credits")));
    }

    public record OrderPostings(UUID orderId, long capturedMinor, boolean captureReversed, long refundedMinor, String currency) {
    }

    public Map<UUID, OrderPostings> postingsByOrder() {
        Map<UUID, OrderPostings> result = new HashMap<>();
        jdbc.query("""
                SELECT e.order_id, e.currency,
                       COALESCE(sum(l.amount_minor) FILTER (WHERE e.kind = 'CAPTURE' AND l.direction = 'DEBIT'), 0)  AS captured,
                       COALESCE(sum(l.amount_minor) FILTER (WHERE e.kind = 'REFUND' AND l.direction = 'CREDIT'), 0)  AS refunded,
                       bool_or(e.kind = 'REVERSAL') AS reversed
                FROM journal_entry e JOIN journal_line l ON l.entry_id = e.id
                WHERE e.order_id IS NOT NULL
                GROUP BY e.order_id, e.currency""", rs -> {
            UUID orderId = rs.getObject("order_id", UUID.class);
            result.put(orderId, new OrderPostings(orderId, rs.getLong("captured"), rs.getBoolean("reversed"),
                    rs.getLong("refunded"), rs.getString("currency")));
        });
        return result;
    }

    // ------------------------------------------------------------------ mappers

    private static final RowMapper<AccountRow> ACCOUNT = (rs, i) -> new AccountRow(
            rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
            AccountType.valueOf(rs.getString("type")), rs.getString("currency"), rs.getString("status"),
            rs.getLong("balance_minor"), rs.getLong("debits_minor"), rs.getLong("credits_minor"),
            instant(rs, "updated_at"));

    private static final RowMapper<EntryRow> ENTRY = (rs, i) -> new EntryRow(
            rs.getObject("id", UUID.class), rs.getString("external_ref"), rs.getObject("order_id", UUID.class),
            EntryKind.valueOf(rs.getString("kind")), rs.getObject("reverses_entry_id", UUID.class),
            rs.getString("currency"), rs.getString("description"), instant(rs, "created_at"));

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }
}
