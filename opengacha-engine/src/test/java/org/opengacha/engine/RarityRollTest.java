package org.opengacha.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.opengacha.engine.ReferenceTables.ARIA;
import static org.opengacha.engine.ReferenceTables.item;
import static org.opengacha.engine.ReferenceTables.limitedCharacter;
import static org.opengacha.engine.ReferenceTables.state;

import org.junit.jupiter.api.Test;
import org.opengacha.common.id.PoolId;
import org.opengacha.engine.table.RateTable;
import org.opengacha.testing.ScriptedRandom;

/** Plan 2.3: tier rates, pity, collisions and counter updates, with scripted draws. */
class RarityRollTest {

    private final RateTable table = limitedCharacter();

    @Test
    void filler3StarIncrementsEveryPityCounter() {
        ScriptedRandom random = ScriptedRandom.of(999_999, 2); // tier, item in a single pool
        PullOutcome outcome = PullEngine.pull(table, PityState.EMPTY, random);

        assertThat(outcome.result().rarity()).isEqualTo(3);
        assertThat(outcome.result().item()).isEqualTo(item("wpn_3c"));
        assertThat(outcome.result().pool()).isEqualTo(new PoolId("pool_weapons_3"));
        assertThat(outcome.result().branchPath()).isEmpty();
        assertThat(outcome.result().pityTriggered()).isEqualTo(PityTrigger.NONE);
        assertThat(outcome.state()).isEqualTo(state("since_5", 1, "since_4", 1));
        random.assertExhausted();
    }

    @Test
    void tiersOccupyTheDrawFromTheHighestRarityDown() {
        assertThat(rarity(PityState.EMPTY, 5_999, 0)).isEqualTo(5);
        assertThat(rarity(PityState.EMPTY, 6_000, 0, 0)).isEqualTo(4);
        assertThat(rarity(PityState.EMPTY, 56_999, 0, 0)).isEqualTo(4);
        assertThat(rarity(PityState.EMPTY, 57_000, 0)).isEqualTo(3);
    }

    @Test
    void topTierHitResetsBothCounters() {
        PullOutcome outcome = PullEngine.pull(table, state("since_5", 10, "since_4", 3), ScriptedRandom.of(0, 0));

        assertThat(outcome.result().rarity()).isEqualTo(5);
        assertThat(outcome.state()).isEqualTo(PityState.EMPTY);
    }

    @Test
    void fourStarHitResetsOnlyItsOwnCounter() {
        PullOutcome outcome = PullEngine.pull(table, state("since_5", 10, "since_4", 3), ScriptedRandom.of(6_000, 0, 0));

        assertThat(outcome.result().rarity()).isEqualTo(4);
        assertThat(outcome.state()).isEqualTo(state("since_5", 11));
    }

    @Test
    void softPityStartsAtItsStartPull() {
        // since_5 = 72: this is pull 73, still the base rate
        assertThat(rarity(state("since_5", 72), 6_000, 0, 0)).isEqualTo(4);
        // since_5 = 73: pull 74, 0.6 % + 6 % = 6.6 %
        PullOutcome soft = PullEngine.pull(table, state("since_5", 73), ScriptedRandom.of(65_999, 0));
        assertThat(soft.result().rarity()).isEqualTo(5);
        assertThat(soft.result().pityTriggered()).isEqualTo(PityTrigger.SOFT);
        assertThat(rarity(state("since_5", 73), 66_000, 0, 0)).isEqualTo(4);
    }

    @Test
    void hardPityNeedsNoTierDraw() {
        ScriptedRandom random = ScriptedRandom.of(0); // only the 50/50 draw
        PullOutcome outcome = PullEngine.pull(table, state("since_5", 89), random);

        assertThat(outcome.result().rarity()).isEqualTo(5);
        assertThat(outcome.result().item()).isEqualTo(ARIA);
        assertThat(outcome.result().pityTriggered()).isEqualTo(PityTrigger.HARD);
        random.assertExhausted();
    }

    @Test
    void counterAboveALoweredHardPityTriggersItOnTheNextPull() {
        PullOutcome outcome = PullEngine.pull(table, state("since_5", 150), ScriptedRandom.of(0));

        assertThat(outcome.result().pityTriggered()).isEqualTo(PityTrigger.HARD);
    }

    @Test
    void whenBothHardPitiesAreDueTheHigherTierWins() {
        PullOutcome outcome = PullEngine.pull(table, state("since_5", 89, "since_4", 9), ScriptedRandom.of(500_000, 0));

        assertThat(outcome.result().rarity()).isEqualTo(5);
        assertThat(outcome.result().item()).isEqualTo(item("char_a"));
        assertThat(outcome.state()).isEqualTo(state("lost_5050", 1));
    }

    @Test
    void lowerTierHardPityMeansThisTierOrBetter() {
        // 5★ at pull 80 has 0.6 % + 7 × 6 % = 42.6 %; the due 4★ takes everything else
        PityState state = state("since_5", 79, "since_4", 9);

        PullOutcome five = PullEngine.pull(table, state, ScriptedRandom.of(425_999, 0));
        assertThat(five.result().rarity()).isEqualTo(5);
        assertThat(five.result().pityTriggered()).isEqualTo(PityTrigger.SOFT);

        PullOutcome four = PullEngine.pull(table, state, ScriptedRandom.of(426_000, 0, 0));
        assertThat(four.result().rarity()).isEqualTo(4);
        assertThat(four.result().pityTriggered()).isEqualTo(PityTrigger.HARD);

        ProbabilityTable odds = Probabilities.current(table, state, null);
        assertThat(odds.tier(5)).isEqualTo(Fraction.of(426_000, 1_000_000));
        assertThat(odds.tier(4)).isEqualTo(Fraction.of(574_000, 1_000_000));
        assertThat(odds.tier(3)).isEqualTo(Fraction.ZERO);
    }

    @Test
    void highSoftPityIsClampedFromTheTopDown() {
        // pull 89: 0.6 % + 16 × 6 % = 96.6 %, leaving 3.4 % of the 4★ tier's 5.1 % and nothing for 3★
        ProbabilityTable odds = Probabilities.current(table, state("since_5", 88), null);

        assertThat(odds.tier(5)).isEqualTo(Fraction.of(966_000, 1_000_000));
        assertThat(odds.tier(4)).isEqualTo(Fraction.of(34_000, 1_000_000));
        assertThat(odds.tier(3)).isEqualTo(Fraction.ZERO);
    }

    @Test
    void countersOfOtherTablesPassThrough() {
        PullOutcome outcome = PullEngine.pull(table, state("other_counter", 5), ScriptedRandom.of(999_999, 0));

        assertThat(outcome.state().get(ReferenceTables.c("other_counter"))).isEqualTo(5);
    }

    private int rarity(PityState state, long... draws) {
        ScriptedRandom random = ScriptedRandom.of(draws);
        int rarity = PullEngine.pull(table, state, random).result().rarity();
        random.assertExhausted();
        return rarity;
    }
}
