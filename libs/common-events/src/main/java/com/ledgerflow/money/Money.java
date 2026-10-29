package com.ledgerflow.money;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Objects;

/**
 * An amount of money in integer minor units (cents, paise, ...) plus an ISO-4217 currency.
 *
 * <p>Money is never a {@code double}: binary floating point cannot represent 0.10 exactly, so sums drift
 * (0.1 + 0.2 != 0.3). A {@code long} of minor units is exact, fast, and maps directly to a Postgres
 * {@code bigint}. All arithmetic uses {@link Math#addExact} style methods so overflow fails loudly instead
 * of silently wrapping.</p>
 */
@JsonAutoDetect(isGetterVisibility = JsonAutoDetect.Visibility.NONE)
public record Money(long amountMinor, String currency) implements Comparable<Money> {

    @JsonCreator
    public Money(@JsonProperty("amountMinor") long amountMinor, @JsonProperty("currency") String currency) {
        Objects.requireNonNull(currency, "currency");
        try {
            Currency.getInstance(currency);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown ISO-4217 currency: " + currency, e);
        }
        this.amountMinor = amountMinor;
        this.currency = currency;
    }

    public static Money of(long amountMinor, String currency) {
        return new Money(amountMinor, currency);
    }

    public static Money zero(String currency) {
        return new Money(0, currency);
    }

    /** Parses a decimal major-unit string such as "12.34" exactly. Rejects more decimals than the currency has. */
    public static Money ofMajor(String decimal, String currency) {
        int digits = fractionDigits(currency);
        BigDecimal value = new BigDecimal(decimal);
        if (value.stripTrailingZeros().scale() > digits) {
            throw new IllegalArgumentException(decimal + " has more than " + digits + " decimals for " + currency);
        }
        return new Money(value.movePointRight(digits).longValueExact(), currency);
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(Math.addExact(amountMinor, other.amountMinor), currency);
    }

    public Money minus(Money other) {
        requireSameCurrency(other);
        return new Money(Math.subtractExact(amountMinor, other.amountMinor), currency);
    }

    public Money times(long multiplier) {
        return new Money(Math.multiplyExact(amountMinor, multiplier), currency);
    }

    public Money negate() {
        return new Money(Math.negateExact(amountMinor), currency);
    }

    /**
     * Returns {@code bps} basis points (1 bps = 0.01%) of this amount, rounded half-even (banker's rounding)
     * to whole minor units. Example: 290 bps of 10_000 = 290.
     */
    public Money basisPoints(int bps) {
        BigDecimal result = BigDecimal.valueOf(amountMinor)
                .multiply(BigDecimal.valueOf(bps))
                .divide(BigDecimal.valueOf(10_000), 0, RoundingMode.HALF_EVEN);
        return new Money(result.longValueExact(), currency);
    }

    /**
     * Splits this amount by the given ratios without losing a single minor unit (largest remainder method).
     * {@code Money.of(100, "USD").allocate(1, 1, 1)} returns 34, 33, 33.
     */
    public List<Money> allocate(int... ratios) {
        if (ratios.length == 0) {
            throw new IllegalArgumentException("at least one ratio required");
        }
        long total = 0;
        for (int r : ratios) {
            if (r < 0) {
                throw new IllegalArgumentException("ratios must be >= 0");
            }
            total = Math.addExact(total, r);
        }
        if (total == 0) {
            throw new IllegalArgumentException("ratios must not all be zero");
        }
        long remainder = amountMinor;
        List<Money> parts = new ArrayList<>(ratios.length);
        for (int r : ratios) {
            long share = Math.multiplyExact(amountMinor, r) / total;
            parts.add(new Money(share, currency));
            remainder -= share;
        }
        for (int i = 0; remainder != 0; i = (i + 1) % parts.size()) {
            if (ratios[i] == 0) {
                continue;
            }
            long step = remainder > 0 ? 1 : -1;
            parts.set(i, new Money(parts.get(i).amountMinor + step, currency));
            remainder -= step;
        }
        return parts;
    }

    public boolean isPositive() {
        return amountMinor > 0;
    }

    public boolean isNegative() {
        return amountMinor < 0;
    }

    public boolean isZero() {
        return amountMinor == 0;
    }

    public boolean isGreaterThan(Money other) {
        requireSameCurrency(other);
        return amountMinor > other.amountMinor;
    }

    public static int fractionDigits(String currency) {
        return Math.max(Currency.getInstance(currency).getDefaultFractionDigits(), 0);
    }

    /** Human readable form, e.g. "USD 12.34". Uses BigDecimal so no floating point is involved. */
    public String format() {
        return currency + " " + BigDecimal.valueOf(amountMinor).movePointLeft(fractionDigits(currency)).toPlainString();
    }

    @Override
    public int compareTo(Money other) {
        requireSameCurrency(other);
        return Long.compare(amountMinor, other.amountMinor);
    }

    private void requireSameCurrency(Money other) {
        if (!currency.equals(other.currency)) {
            throw new CurrencyMismatchException(currency, other.currency);
        }
    }

    @Override
    public String toString() {
        return format();
    }

    public static final class CurrencyMismatchException extends IllegalArgumentException {
        public CurrencyMismatchException(String a, String b) {
            super("Currency mismatch: " + a + " vs " + b);
        }
    }
}
