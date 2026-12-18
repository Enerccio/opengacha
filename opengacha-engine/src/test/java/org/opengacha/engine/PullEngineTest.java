package org.opengacha.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.opengacha.engine.table.RateTable;
import org.opengacha.testing.SeededRandom;

/** Plan 2.5: the pull function is pure, and a multi-pull is a chain of single pulls. */
class PullEngineTest {

    private final RateTable table = ReferenceTables.limitedCharacter();

    @Test
    void sameInputsGiveTheSameOutcome() {
        PityState state = ReferenceTables.state("since_5", 80, "lost_5050", 1);

        for (long seed = 0; seed < 50; seed++) {
            assertThat(PullEngine.pull(table, state, new SeededRandom(seed)))
                    .isEqualTo(PullEngine.pull(table, state, new SeededRandom(seed)));
        }
    }

    @Test
    void tenPullEqualsTenSinglePulls() {
        List<PullOutcome> batch = PullEngine.pullMany(table, PityState.EMPTY, new SeededRandom(7), 10, null);

        SeededRandom random = new SeededRandom(7);
        List<PullOutcome> singles = new ArrayList<>();
        PityState state = PityState.EMPTY;
        for (int i = 0; i < 10; i++) {
            PullOutcome outcome = PullEngine.pull(table, state, random);
            singles.add(outcome);
            state = outcome.state();
        }

        assertThat(batch).isEqualTo(singles);
        assertThat(batch.getLast().state().get(ReferenceTables.c("since_5"))).isPositive();
    }

    @Test
    void longRunsCarryPityForward() {
        List<PullOutcome> run = PullEngine.pullMany(table, PityState.EMPTY, new SeededRandom(3), 200, null);

        assertThat(run).anySatisfy(outcome -> assertThat(outcome.result().rarity()).isEqualTo(5));
        assertThat(run).hasSize(200);
    }

    @Test
    void rejectsAnEmptyBatch() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> PullEngine.pullMany(table, PityState.EMPTY, new SeededRandom(1), 0, null));
    }
}
