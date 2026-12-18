package org.opengacha.common.random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SeededRandomSourceTest {

    @Test
    void sameSeedSameSequence() {
        SeededRandomSource a = new SeededRandomSource(42);
        SeededRandomSource b = new SeededRandomSource(42);
        for (int i = 0; i < 100; i++) {
            assertThat(a.nextInt(1_000_000)).isEqualTo(b.nextInt(1_000_000));
            assertThat(a.nextLong()).isEqualTo(b.nextLong());
        }
        assertThatIllegalArgumentException().isThrownBy(() -> a.nextInt(0));
    }

    @Test
    void derivedSeedsAreDistinctAndStable() {
        Set<Long> seeds = new HashSet<>();
        for (int i = 0; i < 10_000; i++) {
            seeds.add(SeededRandomSource.derive(7, i));
        }
        assertThat(seeds).hasSize(10_000);
        assertThat(SeededRandomSource.derive(7, 3)).isEqualTo(SeededRandomSource.derive(7, 3));
        assertThat(SeededRandomSource.derive(7, 3)).isNotEqualTo(SeededRandomSource.derive(8, 3));
    }
}
