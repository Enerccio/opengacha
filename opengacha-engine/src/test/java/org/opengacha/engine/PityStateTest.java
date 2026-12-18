package org.opengacha.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.opengacha.engine.ReferenceTables.c;

import java.util.Map;
import org.junit.jupiter.api.Test;

class PityStateTest {

    @Test
    void missingCountersReadAsZeroAndZerosAreNotStored() {
        PityState state = PityState.EMPTY.with(c("since_5"), 3).with(c("since_4"), 0);

        assertThat(state.get(c("since_5"))).isEqualTo(3);
        assertThat(state.get(c("unknown"))).isZero();
        assertThat(state.values()).containsOnlyKeys(c("since_5"));
        assertThat(state.with(c("since_5"), 0)).isEqualTo(PityState.EMPTY);
    }

    @Test
    void isImmutable() {
        PityState state = PityState.EMPTY.with(c("a"), 1);
        state.with(c("a"), 2);

        assertThat(state.get(c("a"))).isEqualTo(1);
    }

    @Test
    void rejectsNegativeCounters() {
        assertThatIllegalArgumentException().isThrownBy(() -> new PityState(Map.of(c("a"), -1)));
    }
}
