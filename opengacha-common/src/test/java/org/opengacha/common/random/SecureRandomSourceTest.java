package org.opengacha.common.random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SecureRandomSourceTest {

    private final RandomSource random = new SecureRandomSource();

    @Test
    void nextIntStaysInsideTheBound() {
        Set<Integer> seen = new HashSet<>();
        for (int i = 0; i < 2_000; i++) {
            int value = random.nextInt(6);
            assertThat(value).isBetween(0, 5);
            seen.add(value);
        }
        assertThat(seen).hasSize(6);
        assertThat(random.nextInt(1)).isZero();
    }

    @Test
    void nextIntRejectsNonPositiveBounds() {
        assertThatIllegalArgumentException().isThrownBy(() -> random.nextInt(0));
        assertThatIllegalArgumentException().isThrownBy(() -> random.nextInt(-3));
    }

    @Test
    void nextLongVaries() {
        assertThat(random.nextLong()).isNotEqualTo(random.nextLong());
    }
}
