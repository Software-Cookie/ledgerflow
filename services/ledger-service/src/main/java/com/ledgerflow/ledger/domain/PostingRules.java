package com.ledgerflow.ledger.domain;

import com.ledgerflow.money.Money;

import java.util.List;
import java.util.UUID;

/**
 * The accounting rules of the platform, as pure functions (no I/O, trivially unit-testable).
 *
 * <pre>
 * CAPTURE  (customer pays A, fee F):   DR customer-funds  A
 *                                      CR merchant        A - F
 *                                      CR platform-fees       F
 *
 * REFUND   (full refund, fee returned): DR merchant        A - F
 *                                      DR refunds             F   (contra-revenue: gross revenue stays visible)
 *                                      CR customer-funds  A
 *
 * REVERSAL (saga compensation):        every CAPTURE line with debit and credit swapped
 * </pre>
 */
public final class PostingRules {

    public static String captureRef(UUID orderId) {
        return "order:" + orderId + ":capture";
    }

    public static String refundRef(UUID orderId) {
        return "order:" + orderId + ":refund";
    }

    public static String reversalRef(UUID orderId) {
        return "order:" + orderId + ":reversal";
    }

    /** Platform fee in basis points of the amount, banker's rounding, never more than the amount. */
    public static Money fee(Money amount, int feeBps) {
        if (feeBps < 0 || feeBps > 10_000) {
            throw new IllegalArgumentException("fee bps must be within 0..10000, got " + feeBps);
        }
        return amount.basisPoints(feeBps);
    }

    public static JournalEntryDraft capture(UUID orderId, String merchantId, Money amount, int feeBps) {
        requirePositive(amount);
        Money fee = fee(amount, feeBps);
        Money merchantShare = amount.minus(fee);
        String cur = amount.currency();
        List<PostingLine> lines = new java.util.ArrayList<>();
        lines.add(PostingLine.debit(AccountRef.customerFunds(cur), amount));
        if (merchantShare.isPositive()) {
            lines.add(PostingLine.credit(AccountRef.merchant(merchantId, cur), merchantShare));
        }
        if (fee.isPositive()) {
            lines.add(PostingLine.credit(AccountRef.platformFees(cur), fee));
        }
        return new JournalEntryDraft(captureRef(orderId), orderId, EntryKind.CAPTURE, cur,
                "Capture for order " + orderId + " (fee " + fee + ")", lines);
    }

    /** Builds a refund from the original capture so the same fee is returned, whatever the fee rate is today. */
    public static JournalEntryDraft refund(UUID orderId, List<PostingLine> captureLines, String currency) {
        Money amount = sum(captureLines, Direction.DEBIT, currency);
        Money fee = captureLines.stream()
                .filter(l -> l.direction() == Direction.CREDIT && l.account().type() == AccountType.REVENUE)
                .map(PostingLine::amount).reduce(Money.zero(currency), Money::plus);
        List<PostingLine> lines = new java.util.ArrayList<>();
        for (PostingLine l : captureLines) {
            if (l.direction() == Direction.CREDIT && l.account().type() == AccountType.LIABILITY) {
                lines.add(PostingLine.debit(l.account(), l.amount()));
            }
        }
        if (fee.isPositive()) {
            lines.add(PostingLine.debit(AccountRef.refunds(currency), fee));
        }
        lines.add(PostingLine.credit(AccountRef.customerFunds(currency), amount));
        return new JournalEntryDraft(refundRef(orderId), orderId, EntryKind.REFUND, currency,
                "Refund for order " + orderId, lines);
    }

    public static JournalEntryDraft reversal(UUID orderId, List<PostingLine> captureLines, String currency, String reason) {
        List<PostingLine> mirrored = captureLines.stream().map(PostingLine::reversed).toList();
        return new JournalEntryDraft(reversalRef(orderId), orderId, EntryKind.REVERSAL, currency,
                "Reversal of capture for order " + orderId + ": " + reason, mirrored);
    }

    private static Money sum(List<PostingLine> lines, Direction direction, String currency) {
        return lines.stream().filter(l -> l.direction() == direction).map(PostingLine::amount)
                .reduce(Money.zero(currency), Money::plus);
    }

    private static void requirePositive(Money amount) {
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("Amount must be positive: " + amount);
        }
    }

    private PostingRules() {
    }
}
