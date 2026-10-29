package com.ledgerflow.money;

import com.ledgerflow.events.EventJson;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MoneyTest {

    @Test
    void addsAndSubtractsExactly() {
        Money a = Money.of(10, "USD");
        Money b = Money.of(20, "USD");
        // the classic floating point failure: 0.1 + 0.2 != 0.3 - with minor units it is exact
        assertThat(a.plus(b)).isEqualTo(Money.of(30, "USD"));
        assertThat(b.minus(a)).isEqualTo(a);
        assertThat(a.minus(b).isNegative()).isTrue();
        assertThat(a.negate()).isEqualTo(Money.of(-10, "USD"));
        assertThat(a.times(3)).isEqualTo(Money.of(30, "USD"));
    }

    @Test
    void refusesToMixCurrencies() {
        assertThatThrownBy(() -> Money.of(1, "USD").plus(Money.of(1, "EUR")))
                .isInstanceOf(Money.CurrencyMismatchException.class);
        assertThatThrownBy(() -> Money.of(1, "USD").compareTo(Money.of(1, "INR")))
                .isInstanceOf(Money.CurrencyMismatchException.class);
    }

    @Test
    void rejectsUnknownCurrency() {
        assertThatThrownBy(() -> Money.of(1, "XYZ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Money.of(1, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void overflowFailsLoudly() {
        assertThatThrownBy(() -> Money.of(Long.MAX_VALUE, "USD").plus(Money.of(1, "USD")))
                .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> Money.of(Long.MAX_VALUE, "USD").times(2)).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void basisPointsUseBankersRounding() {
        assertThat(Money.of(10_000, "USD").basisPoints(290)).isEqualTo(Money.of(290, "USD"));
        // 2.5 -> 2 (round half to even), 3.5 -> 4
        assertThat(Money.of(250, "USD").basisPoints(100)).isEqualTo(Money.of(2, "USD"));
        assertThat(Money.of(350, "USD").basisPoints(100)).isEqualTo(Money.of(4, "USD"));
    }

    @Test
    void allocateNeverLosesACent() {
        List<Money> parts = Money.of(100, "USD").allocate(1, 1, 1);
        assertThat(parts).containsExactly(Money.of(34, "USD"), Money.of(33, "USD"), Money.of(33, "USD"));
        assertThat(parts.stream().mapToLong(Money::amountMinor).sum()).isEqualTo(100);

        List<Money> negative = Money.of(-5, "USD").allocate(1, 1);
        assertThat(negative.stream().mapToLong(Money::amountMinor).sum()).isEqualTo(-5);

        List<Money> withZero = Money.of(7, "USD").allocate(0, 1, 1);
        assertThat(withZero.get(0)).isEqualTo(Money.zero("USD"));
        assertThat(withZero.stream().mapToLong(Money::amountMinor).sum()).isEqualTo(7);

        assertThatThrownBy(() -> Money.of(1, "USD").allocate()).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Money.of(1, "USD").allocate(0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Money.of(1, "USD").allocate(-1, 2)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void parsesAndFormatsMajorUnitsUsingCurrencyDigits() {
        assertThat(Money.ofMajor("12.34", "USD")).isEqualTo(Money.of(1234, "USD"));
        assertThat(Money.ofMajor("12.30", "USD")).isEqualTo(Money.of(1230, "USD"));
        assertThat(Money.ofMajor("500", "JPY")).isEqualTo(Money.of(500, "JPY")); // yen has no minor unit
        assertThat(Money.ofMajor("1.234", "KWD")).isEqualTo(Money.of(1234, "KWD")); // dinar has 3
        assertThatThrownBy(() -> Money.ofMajor("1.234", "USD")).isInstanceOf(IllegalArgumentException.class);

        assertThat(Money.of(1234, "USD").format()).isEqualTo("USD 12.34");
        assertThat(Money.of(5, "INR").toString()).isEqualTo("INR 0.05");
        assertThat(Money.of(500, "JPY").format()).isEqualTo("JPY 500");
    }

    @Test
    void comparisonsAndPredicates() {
        assertThat(Money.of(2, "USD").isGreaterThan(Money.of(1, "USD"))).isTrue();
        assertThat(Money.zero("USD").isZero()).isTrue();
        assertThat(Money.of(1, "USD").isPositive()).isTrue();
        assertThat(Money.of(1, "USD").compareTo(Money.of(2, "USD"))).isNegative();
    }

    @Test
    void jsonRoundTrip() throws Exception {
        String json = EventJson.write(Money.of(1999, "EUR"));
        assertThat(json).isEqualTo("{\"amountMinor\":1999,\"currency\":\"EUR\"}");
        assertThat(EventJson.mapper().readValue(json, Money.class)).isEqualTo(Money.of(1999, "EUR"));
    }
}
