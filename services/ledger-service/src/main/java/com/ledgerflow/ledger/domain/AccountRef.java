package com.ledgerflow.ledger.domain;

import java.util.Objects;

/**
 * Identifies a ledger account by a stable, human readable code such as {@code merchant:acme:USD}.
 * Accounts are per currency: we never add USD to EUR.
 */
public record AccountRef(String code, String name, AccountType type, String currency) {

    public AccountRef {
        Objects.requireNonNull(code);
        Objects.requireNonNull(type);
        Objects.requireNonNull(currency);
    }

    public static AccountRef customerFunds(String currency) {
        return new AccountRef("customer-funds:" + currency, "Customer funds at provider (" + currency + ")", AccountType.ASSET, currency);
    }

    public static AccountRef merchant(String merchantId, String currency) {
        return new AccountRef("merchant:" + merchantId + ":" + currency, "Payable to merchant " + merchantId + " (" + currency + ")",
                AccountType.LIABILITY, currency);
    }

    public static AccountRef platformFees(String currency) {
        return new AccountRef("platform-fees:" + currency, "Platform fee revenue (" + currency + ")", AccountType.REVENUE, currency);
    }

    public static AccountRef refunds(String currency) {
        return new AccountRef("refunds:" + currency, "Refunded fees (" + currency + ")", AccountType.CONTRA_REVENUE, currency);
    }
}
