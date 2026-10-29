package com.ledgerflow.ledger.domain;

/**
 * Account types and their "normal" side. A debit increases a debit-normal account (assets) and decreases a
 * credit-normal one (liabilities, revenue). The accounting equation Assets = Liabilities + Equity + Revenue - ...
 * holds because every entry has equal debits and credits.
 */
public enum AccountType {
    /** Money we hold, e.g. customer funds sitting at the payment provider. */
    ASSET(Direction.DEBIT),
    /** Money we owe, e.g. payable to merchants. */
    LIABILITY(Direction.CREDIT),
    /** Platform fee income. */
    REVENUE(Direction.CREDIT),
    /** Reduces revenue (refunded fees). Kept separate so gross revenue stays visible. */
    CONTRA_REVENUE(Direction.DEBIT),
    EQUITY(Direction.CREDIT);

    private final Direction normal;

    AccountType(Direction normal) {
        this.normal = normal;
    }

    public Direction normalSide() {
        return normal;
    }

    /** Signed change to the account balance (in its normal direction) for a line. */
    public long balanceDelta(Direction direction, long amountMinor) {
        return direction == normal ? amountMinor : -amountMinor;
    }
}
