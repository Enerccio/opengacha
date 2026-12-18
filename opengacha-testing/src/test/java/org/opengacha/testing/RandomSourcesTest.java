package org.opengacha.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class RandomSourcesTest {

    @Test
    void scriptedReturnsItsValuesInOrder() {
        ScriptedRandom random = ScriptedRandom.of(5_999, 0).then(123_456_789_012L);

        assertThat(random.remaining()).isEqualTo(3);
        assertThat(random.nextInt(1_000_000)).isEqualTo(5_999);
        assertThat(random.nextInt(2)).isZero();
        assertThat(random.nextLong()).isEqualTo(123_456_789_012L);
        assertThat(random.remaining()).isZero();
        random.assertExhausted();
    }

    @Test
    void scriptedFailsWhenExhausted() {
        ScriptedRandom random = ScriptedRandom.of(1);
        random.nextInt(10);

        assertThatExceptionOfType(AssertionError.class)
                .isThrownBy(() -> random.nextInt(10))
                .withMessageContaining("exhausted after 1 value(s)");
        assertThatExceptionOfType(AssertionError.class).isThrownBy(random::nextLong);
    }

    @Test
    void scriptedFailsWhenAValueDoesNotFitTheBound() {
        assertThatExceptionOfType(AssertionError.class)
                .isThrownBy(() -> ScriptedRandom.of(10).nextInt(10))
                .withMessageContaining("outside [0, 10)");
        assertThatExceptionOfType(AssertionError.class).isThrownBy(() -> ScriptedRandom.of(-1).nextInt(10));
        assertThatIllegalArgumentException().isThrownBy(() -> ScriptedRandom.of(0).nextInt(0));
    }

    @Test
    void scriptedReportsUnusedValues() {
        ScriptedRandom random = ScriptedRandom.of(1, 2, 3);
        random.nextInt(10);

        assertThatExceptionOfType(AssertionError.class)
                .isThrownBy(random::assertExhausted)
                .withMessageContaining("2 scripted random value(s) were never used");
    }

    @Test
    void seededIsReproducible() {
        assertThat(draw(new SeededRandom(42))).isEqualTo(draw(new SeededRandom(42)));
        assertThat(draw(new SeededRandom(42))).isNotEqualTo(draw(new SeededRandom(43)));
    }

    @Test
    void seededStaysInsideTheBoundAndCoversIt() {
        SeededRandom random = new SeededRandom(7);
        int[] counts = new int[10];

        for (int i = 0; i < 100_000; i++) {
            counts[random.nextInt(10)]++;
        }

        // each bucket expects 10,000; 5 standard deviations is about 475
        for (int count : counts) {
            assertThat(count).isBetween(9_500, 10_500);
        }
        assertThatIllegalArgumentException().isThrownBy(() -> random.nextInt(0));
    }

    private static List<Long> draw(SeededRandom random) {
        List<Long> values = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            values.add((long) random.nextInt(1_000_000));
            values.add(random.nextLong());
        }
        return values;
    }
}
