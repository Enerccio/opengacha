package org.opengacha.common.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class PpmTest {

    @Test
    void range() {
        assertThat(new Ppm(0)).isEqualTo(Ppm.ZERO);
        assertThat(new Ppm(1_000_000)).isEqualTo(Ppm.ONE);
        assertThatIllegalArgumentException().isThrownBy(() -> new Ppm(-1));
        assertThatIllegalArgumentException().isThrownBy(() -> new Ppm(1_000_001));
    }

    @Test
    void plusIsChecked() {
        assertThat(new Ppm(6_000).plus(new Ppm(51_000))).isEqualTo(new Ppm(57_000));
        assertThat(new Ppm(400_000).plus(new Ppm(600_000))).isEqualTo(Ppm.ONE);
        assertThatExceptionOfType(ArithmeticException.class)
                .isThrownBy(() -> new Ppm(400_001).plus(new Ppm(600_000)));
    }

    @Test
    void plusCappedStopsAtCertainty() {
        assertThat(new Ppm(6_000).plusCapped(new Ppm(60_000))).isEqualTo(new Ppm(66_000));
        assertThat(new Ppm(966_000).plusCapped(new Ppm(60_000))).isEqualTo(Ppm.ONE);
        assertThat(Ppm.ONE.plusCapped(Ppm.ONE)).isEqualTo(Ppm.ONE);
    }

    @Test
    void minusIsChecked() {
        assertThat(Ppm.ONE.minus(new Ppm(57_000))).isEqualTo(new Ppm(943_000));
        assertThatExceptionOfType(ArithmeticException.class).isThrownBy(() -> new Ppm(1).minus(new Ppm(2)));
    }

    @Test
    void complementAndPredicates() {
        assertThat(new Ppm(6_000).complement()).isEqualTo(new Ppm(994_000));
        assertThat(Ppm.ZERO.isZero()).isTrue();
        assertThat(Ppm.ONE.isCertain()).isTrue();
        assertThat(new Ppm(1).isZero()).isFalse();
        assertThat(new Ppm(999_999).isCertain()).isFalse();
    }

    @Test
    void ordering() {
        assertThat(new Ppm(1)).isLessThan(new Ppm(2));
        assertThat(new Ppm(6_000).toString()).isEqualTo("6000ppm");
    }
}
