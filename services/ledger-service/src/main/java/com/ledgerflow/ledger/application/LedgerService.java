package com.ledgerflow.ledger.application;

import com.ledgerflow.ledger.domain.EntryKind;
import com.ledgerflow.ledger.domain.JournalEntryDraft;
import com.ledgerflow.ledger.domain.PostingLine;
import com.ledgerflow.ledger.domain.PostingRules;
import com.ledgerflow.ledger.persistence.LedgerRepository;
import com.ledgerflow.ledger.persistence.LedgerRepository.AccountRow;
import com.ledgerflow.ledger.persistence.LedgerRepository.EntryRow;
import com.ledgerflow.money.Money;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Posts journal entries. Every method is idempotent: the external ref ({@code order:<id>:capture}) is unique,
 * so a retried or duplicated command returns the existing entry instead of posting twice.
 */
@Service
public class LedgerService {

    private static final Logger log = LoggerFactory.getLogger(LedgerService.class);

    private final LedgerRepository repo;
    private final LedgerProperties properties;
    private final MeterRegistry meters;

    public LedgerService(LedgerRepository repo, LedgerProperties properties, MeterRegistry meters) {
        this.repo = repo;
        this.properties = properties;
        this.meters = meters;
    }

    @Transactional
    public PostingResult postCapture(UUID orderId, String merchantId, Money amount) {
        repo.lockOrder(orderId);
        Optional<EntryRow> existing = repo.findEntry(PostingRules.captureRef(orderId));
        if (existing.isPresent()) {
            return new PostingResult.Posted(existing.get().id(), false);
        }
        if (repo.hasTombstone(orderId)) {
            return reject("ORDER_ALREADY_REVERSED", orderId);
        }
        JournalEntryDraft draft = PostingRules.capture(orderId, merchantId, amount, properties.platformFeeBps());
        Map<String, AccountRow> accounts = ensureAccounts(draft.lines());
        AccountRow merchant = accounts.values().stream().filter(a -> a.code().startsWith("merchant:")).findFirst().orElse(null);
        if (merchant != null && "FROZEN".equals(merchant.status())) {
            return reject("MERCHANT_ACCOUNT_FROZEN", orderId);
        }
        return write(draft, null, accounts);
    }

    @Transactional
    public PostingResult postRefund(UUID orderId) {
        repo.lockOrder(orderId);
        Optional<EntryRow> existing = repo.findEntry(PostingRules.refundRef(orderId));
        if (existing.isPresent()) {
            return new PostingResult.Posted(existing.get().id(), false);
        }
        Optional<EntryRow> capture = repo.findEntry(PostingRules.captureRef(orderId));
        if (capture.isEmpty()) {
            return reject("NO_CAPTURE_TO_REFUND", orderId);
        }
        if (repo.findReversalOf(capture.get().id()).isPresent()) {
            return reject("CAPTURE_ALREADY_REVERSED", orderId);
        }
        List<PostingLine> captureLines = repo.postingLines(capture.get().id());
        JournalEntryDraft draft = PostingRules.refund(orderId, captureLines, capture.get().currency());
        return write(draft, null, ensureAccounts(draft.lines()));
    }

    /** Compensation. Safe whether or not the capture happened, and safe to repeat. */
    @Transactional
    public PostingResult reverseCapture(UUID orderId, String reason) {
        repo.lockOrder(orderId);
        Optional<EntryRow> capture = repo.findEntry(PostingRules.captureRef(orderId));
        if (capture.isEmpty()) {
            repo.insertTombstone(orderId, reason);
            log.info("Reverse for order {} arrived before any capture: tombstone written", orderId);
            return new PostingResult.Reversed(null);
        }
        Optional<EntryRow> reversal = repo.findReversalOf(capture.get().id());
        if (reversal.isPresent()) {
            return new PostingResult.Reversed(reversal.get().id());
        }
        Optional<EntryRow> refund = repo.findEntry(PostingRules.refundRef(orderId));
        if (refund.isPresent()) {
            log.warn("Order {} was already refunded; nothing left to reverse", orderId);
            return new PostingResult.Reversed(refund.get().id());
        }
        List<PostingLine> lines = repo.postingLines(capture.get().id());
        JournalEntryDraft draft = PostingRules.reversal(orderId, lines, capture.get().currency(), reason);
        PostingResult result = write(draft, capture.get().id(), ensureAccounts(draft.lines()));
        return new PostingResult.Reversed(((PostingResult.Posted) result).entryId());
    }

    @Transactional
    public boolean setAccountStatus(String code, boolean frozen) {
        return repo.setStatus(code, frozen ? "FROZEN" : "ACTIVE") == 1;
    }

    private PostingResult write(JournalEntryDraft draft, UUID reverses, Map<String, AccountRow> accounts) {
        Optional<UUID> entryId = repo.insertEntry(draft, reverses);
        if (entryId.isEmpty()) {
            // Lost a race with a concurrent identical command: the other one posted it.
            return new PostingResult.Posted(repo.findEntry(draft.externalRef()).orElseThrow().id(), false);
        }
        Map<String, UUID> ids = new HashMap<>();
        accounts.forEach((code, row) -> ids.put(code, row.id()));
        repo.insertLines(entryId.get(), draft.lines(), ids);

        Map<UUID, long[]> deltas = new HashMap<>();
        for (PostingLine line : draft.lines()) {
            AccountRow account = accounts.get(line.account().code());
            long amount = line.amount().amountMinor();
            long[] d = deltas.computeIfAbsent(account.id(), k -> new long[3]);
            d[0] = Math.addExact(d[0], account.type().balanceDelta(line.direction(), amount));
            if (line.direction() == com.ledgerflow.ledger.domain.Direction.DEBIT) {
                d[1] = Math.addExact(d[1], amount);
            } else {
                d[2] = Math.addExact(d[2], amount);
            }
        }
        repo.applyBalances(deltas);
        meters.counter("ledgerflow.ledger.entries", "kind", draft.kind().name()).increment();
        if (draft.kind() == EntryKind.CAPTURE) {
            meters.counter("ledgerflow.ledger.captured.minor", "currency", draft.currency()).increment(draft.total().amountMinor());
        }
        return new PostingResult.Posted(entryId.get(), true);
    }

    private Map<String, AccountRow> ensureAccounts(List<PostingLine> lines) {
        Map<String, AccountRow> accounts = new HashMap<>();
        for (PostingLine line : lines) {
            accounts.computeIfAbsent(line.account().code(), code -> repo.ensureAccount(line.account()));
        }
        return accounts;
    }

    private PostingResult reject(String reason, UUID orderId) {
        log.info("Ledger rejected posting for order {}: {}", orderId, reason);
        meters.counter("ledgerflow.ledger.rejections", "reason", reason).increment();
        return new PostingResult.Rejected(reason);
    }
}
