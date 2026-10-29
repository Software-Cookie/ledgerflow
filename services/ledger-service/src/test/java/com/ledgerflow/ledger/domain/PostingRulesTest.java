package com.ledgerflow.ledger.domain;

import com.ledgerflow.money.Money;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PostingRulesTest {

    private final UUID order = UUID.randomUUID();

    @Test
    void captureSplitsAmountBetweenMerchantAndPlatform() {
        JournalEntryDraft entry = PostingRules.capture(order, "acme", Money.of(10_000, "USD"), 290);
        assertThat(entry.kind()).isEqualTo(EntryKind.CAPTURE);
        assertThat(entry.externalRef()).isEqualTo("order:" + order + ":capture");
        assertThat(entry.lines()).containsExactly(
                PostingLine.debit(AccountRef.customerFunds("USD"), Money.of(10_000, "USD")),
                PostingLine.credit(AccountRef.merchant("acme", "USD"), Money.of(9_710, "USD")),
                PostingLine.credit(AccountRef.platformFees("USD"), Money.of(290, "USD")));
        assertThat(entry.total()).isEqualTo(Money.of(10_000, "USD"));
    }

    @Test
    void tinyAmountWithZeroFeeStillBalances() {
        JournalEntryDraft entry = PostingRules.capture(order, "acme", Money.of(1, "USD"), 290);
        assertThat(entry.lines()).hasSize(2); // fee rounds to 0, no zero-amount line is written
    }

    @Test
    void hundredPercentFeeHasNoMerchantLine() {
        JournalEntryDraft entry = PostingRules.capture(order, "acme", Money.of(500, "USD"), 10_000);
        assertThat(entry.lines()).extracting(l -> l.account().code()).containsExactly("customer-funds:USD", "platform-fees:USD");
    }

    @Test
    void refundReturnsTheOriginalFeeThroughContraRevenue() {
        JournalEntryDraft capture = PostingRules.capture(order, "acme", Money.of(10_000, "USD"), 290);
        JournalEntryDraft refund = PostingRules.refund(order, capture.lines(), "USD");
        assertThat(refund.kind()).isEqualTo(EntryKind.REFUND);
        assertThat(refund.lines()).containsExactly(
                PostingLine.debit(AccountRef.merchant("acme", "USD"), Money.of(9_710, "USD")),
                PostingLine.debit(AccountRef.refunds("USD"), Money.of(290, "USD")),
                PostingLine.credit(AccountRef.customerFunds("USD"), Money.of(10_000, "USD")));
    }

    @Test
    void reversalMirrorsEveryLine() {
        JournalEntryDraft capture = PostingRules.capture(order, "acme", Money.of(2_500, "EUR"), 290);
        JournalEntryDraft reversal = PostingRules.reversal(order, capture.lines(), "EUR", "timeout");
        assertThat(reversal.kind()).isEqualTo(EntryKind.REVERSAL);
        assertThat(reversal.lines()).hasSize(capture.lines().size());
        for (int i = 0; i < capture.lines().size(); i++) {
            assertThat(reversal.lines().get(i).direction()).isEqualTo(capture.lines().get(i).direction().opposite());
            assertThat(reversal.lines().get(i).amount()).isEqualTo(capture.lines().get(i).amount());
        }
        assertThat(reversal.description()).contains("timeout");
    }

    @Test
    void draftRejectsUnbalancedEntries() {
        assertThatThrownBy(() -> new JournalEntryDraft("x", order, EntryKind.CAPTURE, "USD", "d", List.of(
                PostingLine.debit(AccountRef.customerFunds("USD"), Money.of(100, "USD")),
                PostingLine.credit(AccountRef.platformFees("USD"), Money.of(99, "USD")))))
                .isInstanceOf(UnbalancedEntryException.class).hasMessageContaining("Debits");
    }

    @Test
    void draftRejectsSingleLineAndMixedCurrencies() {
        assertThatThrownBy(() -> new JournalEntryDraft("x", order, EntryKind.CAPTURE, "USD", "d", List.of(
                PostingLine.debit(AccountRef.customerFunds("USD"), Money.of(100, "USD")))))
                .isInstanceOf(UnbalancedEntryException.class).hasMessageContaining("two lines");
        assertThatThrownBy(() -> new JournalEntryDraft("x", order, EntryKind.CAPTURE, "USD", "d", List.of(
                PostingLine.debit(AccountRef.customerFunds("USD"), Money.of(100, "USD")),
                PostingLine.credit(AccountRef.platformFees("EUR"), Money.of(100, "EUR")))))
                .isInstanceOf(UnbalancedEntryException.class).hasMessageContaining("Mixed");
    }

    @Test
    void linesMustBePositiveAndMatchTheAccountCurrency() {
        assertThatThrownBy(() -> PostingLine.debit(AccountRef.customerFunds("USD"), Money.of(0, "USD")))
                .isInstanceOf(UnbalancedEntryException.class);
        assertThatThrownBy(() -> PostingLine.debit(AccountRef.customerFunds("USD"), Money.of(-1, "USD")))
                .isInstanceOf(UnbalancedEntryException.class);
        assertThatThrownBy(() -> PostingLine.credit(AccountRef.customerFunds("USD"), Money.of(5, "EUR")))
                .isInstanceOf(UnbalancedEntryException.class);
    }

    @Test
    void feeValidation() {
        assertThatThrownBy(() -> PostingRules.fee(Money.of(1, "USD"), -1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PostingRules.fee(Money.of(1, "USD"), 10_001)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PostingRules.capture(order, "acme", Money.zero("USD"), 290)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void accountTypesKnowTheirNormalSide() {
        assertThat(AccountType.ASSET.balanceDelta(Direction.DEBIT, 10)).isEqualTo(10);
        assertThat(AccountType.ASSET.balanceDelta(Direction.CREDIT, 10)).isEqualTo(-10);
        assertThat(AccountType.LIABILITY.balanceDelta(Direction.CREDIT, 10)).isEqualTo(10);
        assertThat(AccountType.REVENUE.normalSide()).isEqualTo(Direction.CREDIT);
        assertThat(AccountType.CONTRA_REVENUE.normalSide()).isEqualTo(Direction.DEBIT);
        assertThat(AccountType.EQUITY.balanceDelta(Direction.DEBIT, 3)).isEqualTo(-3);
    }
}
