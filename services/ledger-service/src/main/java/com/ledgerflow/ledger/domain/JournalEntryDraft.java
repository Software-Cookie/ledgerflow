package com.ledgerflow.ledger.domain;

import com.ledgerflow.money.Money;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A journal entry before it is written. The constructor enforces the double-entry invariant, so an unbalanced
 * entry cannot even be represented in memory:
 * <ul>
 *     <li>at least two lines</li>
 *     <li>one currency for all lines</li>
 *     <li>sum(debits) == sum(credits)</li>
 * </ul>
 * The database enforces the same rule again with a deferred constraint trigger (defence in depth).
 */
public record JournalEntryDraft(String externalRef, UUID orderId, EntryKind kind, String currency, String description,
                                List<PostingLine> lines) {

    public JournalEntryDraft {
        Objects.requireNonNull(externalRef);
        Objects.requireNonNull(kind);
        Objects.requireNonNull(currency);
        lines = List.copyOf(lines);
        if (lines.size() < 2) {
            throw new UnbalancedEntryException("A journal entry needs at least two lines, got " + lines.size());
        }
        Money debits = Money.zero(currency);
        Money credits = Money.zero(currency);
        for (PostingLine line : lines) {
            if (!line.amount().currency().equals(currency)) {
                throw new UnbalancedEntryException("Mixed currencies in one entry: " + currency + " and " + line.amount().currency());
            }
            if (line.direction() == Direction.DEBIT) {
                debits = debits.plus(line.amount());
            } else {
                credits = credits.plus(line.amount());
            }
        }
        if (!debits.equals(credits)) {
            throw new UnbalancedEntryException("Debits " + debits + " != credits " + credits + " for " + externalRef);
        }
    }

    public Money total() {
        return lines.stream().filter(l -> l.direction() == Direction.DEBIT).map(PostingLine::amount)
                .reduce(Money.zero(currency), Money::plus);
    }
}
