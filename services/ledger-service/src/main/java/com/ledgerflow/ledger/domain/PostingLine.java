package com.ledgerflow.ledger.domain;

import com.ledgerflow.money.Money;

import java.util.Objects;

/** One side of a journal entry: debit or credit a single account by a positive amount. */
public record PostingLine(AccountRef account, Direction direction, Money amount) {

    public PostingLine {
        Objects.requireNonNull(account);
        Objects.requireNonNull(direction);
        Objects.requireNonNull(amount);
        if (!amount.isPositive()) {
            throw new UnbalancedEntryException("Line amounts must be positive, got " + amount + " on " + account.code());
        }
        if (!amount.currency().equals(account.currency())) {
            throw new UnbalancedEntryException("Line currency " + amount.currency() + " does not match account " + account.code());
        }
    }

    public static PostingLine debit(AccountRef account, Money amount) {
        return new PostingLine(account, Direction.DEBIT, amount);
    }

    public static PostingLine credit(AccountRef account, Money amount) {
        return new PostingLine(account, Direction.CREDIT, amount);
    }

    public PostingLine reversed() {
        return new PostingLine(account, direction.opposite(), amount);
    }
}
