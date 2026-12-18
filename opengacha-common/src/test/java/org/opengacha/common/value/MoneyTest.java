package org.opengacha.common.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class MoneyTest {

    @Test
    void validation() {
        assertThat(Money.of(99, "EUR").currency().getCurrencyCode()).isEqualTo("EUR");
        assertThatIllegalArgumentException().isThrownBy(() -> Money.of(-1, "EUR"));
        assertThatIllegalArgumentException().isThrownBy(() -> Money.of(1, "NOPE"));
    }

    @Test
    void plusRequiresTheSameCurrency() {
        assertThat(Money.of(99, "EUR").plus(Money.of(499, "EUR"))).isEqualTo(Money.of(598, "EUR"));
        assertThatIllegalArgumentException().isThrownBy(() -> Money.of(99, "EUR").plus(Money.of(99, "USD")));
        assertThatExceptionOfType(ArithmeticException.class)
                .isThrownBy(() -> Money.of(Long.MAX_VALUE, "EUR").plus(Money.of(1, "EUR")));
    }

    @Test
    void times() {
        assertThat(Money.of(99, "EUR").times(3)).isEqualTo(Money.of(297, "EUR"));
        assertThatIllegalArgumentException().isThrownBy(() -> Money.of(99, "EUR").times(-1));
        assertThatExceptionOfType(ArithmeticException.class)
                .isThrownBy(() -> Money.of(Long.MAX_VALUE, "EUR").times(2));
    }

    @Test
    void scaledPricesAPullFromAPack() {
        // 60 gems cost 0.99 EUR, so a 160-gem pull is 2.64 EUR
        assertThat(Money.of(99, "EUR").scaled(160, 60)).isEqualTo(Money.of(264, "EUR"));
    }

    @Test
    void scaledRoundsHalfUp() {
        assertThat(Money.of(1, "EUR").scaled(1, 2)).isEqualTo(Money.of(1, "EUR"));
        assertThat(Money.of(1, "EUR").scaled(1, 3)).isEqualTo(Money.of(0, "EUR"));
        assertThat(Money.of(2, "EUR").scaled(1, 3)).isEqualTo(Money.of(1, "EUR"));
        assertThat(Money.of(5, "EUR").scaled(1, 2)).isEqualTo(Money.of(3, "EUR"));
        assertThat(Money.of(100, "EUR").scaled(0, 7)).isEqualTo(Money.of(0, "EUR"));
    }

    @Test
    void scaledSurvivesLargeIntermediateValues() {
        Money big = Money.of(Long.MAX_VALUE / 2, "JPY");

        assertThat(big.scaled(4, 4)).isEqualTo(big);
        assertThatExceptionOfType(ArithmeticException.class).isThrownBy(() -> big.scaled(4, 1));
    }

    @Test
    void scaledRejectsBadRatios() {
        assertThatIllegalArgumentException().isThrownBy(() -> Money.of(1, "EUR").scaled(-1, 2));
        assertThatIllegalArgumentException().isThrownBy(() -> Money.of(1, "EUR").scaled(1, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> Money.of(1, "EUR").scaled(1, -2));
    }
}
