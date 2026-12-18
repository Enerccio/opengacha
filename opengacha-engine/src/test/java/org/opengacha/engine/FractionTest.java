package org.opengacha.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.math.BigInteger;
import org.junit.jupiter.api.Test;

class FractionTest {

    @Test
    void keepsLowestTerms() {
        assertThat(Fraction.of(6_000, 1_000_000)).isEqualTo(Fraction.of(3, 500));
        assertThat(Fraction.of(0, 7)).isEqualTo(Fraction.ZERO);
        assertThat(Fraction.of(3, 500).toString()).isEqualTo("3/500");
    }

    @Test
    void arithmetic() {
        assertThat(Fraction.of(1, 3).plus(Fraction.of(1, 6))).isEqualTo(Fraction.of(1, 2));
        assertThat(Fraction.of(2, 3).times(Fraction.of(3, 4))).isEqualTo(Fraction.of(1, 2));
        assertThat(Fraction.of(1, 3).compareTo(Fraction.of(1, 2))).isNegative();
        assertThat(Fraction.of(1, 4).toDouble()).isEqualTo(0.25);
    }

    @Test
    void ppmRoundsHalfUp() {
        assertThat(Fraction.of(9, 32_000).ppm()).isEqualTo(281); // 281.25
        assertThat(Fraction.of(1, 2_000_000).ppm()).isEqualTo(1); // 0.5
        assertThat(Fraction.of(1, 3).ppm()).isEqualTo(333_333);
        assertThat(Fraction.ONE.ppm()).isEqualTo(1_000_000);
    }

    @Test
    void rejectsInvalidValues() {
        assertThatIllegalArgumentException().isThrownBy(() -> Fraction.of(1, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> Fraction.of(-1, 2));
        assertThatIllegalArgumentException().isThrownBy(() -> new Fraction(BigInteger.ONE, BigInteger.valueOf(-2)));
    }
}
