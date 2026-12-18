package org.opengacha.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.opengacha.engine.ReferenceTables.ARIA;
import static org.opengacha.engine.ReferenceTables.BOW;
import static org.opengacha.engine.ReferenceTables.CHARACTER;
import static org.opengacha.engine.ReferenceTables.HALBERD;
import static org.opengacha.engine.ReferenceTables.STANDARD_5_FULL;
import static org.opengacha.engine.ReferenceTables.WEAPONS_3;
import static org.opengacha.engine.ReferenceTables.c;
import static org.opengacha.engine.ReferenceTables.item;
import static org.opengacha.engine.ReferenceTables.state;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.PoolId;
import org.opengacha.common.value.Ppm;
import org.opengacha.engine.table.Distribution;
import org.opengacha.engine.table.FeaturedItem;
import org.opengacha.engine.table.Guarantee;
import org.opengacha.engine.table.OffRate;
import org.opengacha.engine.table.RateTable;
import org.opengacha.engine.table.Tier;
import org.opengacha.engine.table.TierBase;
import org.opengacha.engine.table.WeightedPool;
import org.opengacha.testing.ScriptedRandom;

/** Plan 2.4: distribution walk and item pick, with scripted draws. */
class DistributionTest {

    private static PullOutcome pull(RateTable table, PityState state, long... draws) {
        return pull(table, state, null, draws);
    }

    private static PullOutcome pull(RateTable table, PityState state, org.opengacha.common.id.ItemId target, long... draws) {
        ScriptedRandom random = ScriptedRandom.of(draws);
        PullOutcome outcome = PullEngine.pull(table, state, random, target);
        random.assertExhausted();
        return outcome;
    }

    @Nested
    class RateUp {

        private final RateTable table = ReferenceTables.limitedCharacter();

        @Test
        void wonFiftyFifty() {
            RollResult result = pull(table, PityState.EMPTY, 0, 499_999).result();

            assertThat(result.item()).isEqualTo(ARIA);
            assertThat(result.featured()).isTrue();
            assertThat(result.branchPath()).containsExactly("featured");
            assertThat(result.pool()).isNull();
            assertThat(result.guaranteesUsed()).isEmpty();
        }

        @Test
        void lostFiftyFiftyThenGuaranteed() {
            PullOutcome lost = pull(table, PityState.EMPTY, 0, 500_000, 3);
            assertThat(lost.result().item()).isEqualTo(item("char_d"));
            assertThat(lost.result().featured()).isFalse();
            assertThat(lost.result().branchPath()).containsExactly("off_rate");
            assertThat(lost.result().pool()).isEqualTo(new PoolId("pool_standard_5"));
            assertThat(lost.state()).isEqualTo(state("lost_5050", 1));

            PullOutcome guaranteed = pull(table, lost.state(), 0); // tier draw only
            assertThat(guaranteed.result().item()).isEqualTo(ARIA);
            assertThat(guaranteed.result().guaranteesUsed()).containsExactly(c("lost_5050"));
            assertThat(guaranteed.result().guaranteeUsed()).isTrue();
            assertThat(guaranteed.state()).isEqualTo(PityState.EMPTY);
        }

        @Test
        void picksAmongSeveralFeaturedItems() {
            RollResult result = pull(table, PityState.EMPTY, 6_000, 0, 2).result();

            assertThat(result.rarity()).isEqualTo(4);
            assertThat(result.item()).isEqualTo(item("char_z"));
        }

        @Test
        void seventyFiveTwentyFive() {
            RateTable weapons = ReferenceTables.limitedWeapon();

            assertThat(pull(weapons, PityState.EMPTY, 0, 749_999, 1).result().item()).isEqualTo(BOW);
            PullOutcome off = pull(weapons, PityState.EMPTY, 0, 750_000, 2);
            assertThat(off.result().item()).isEqualTo(item("wpn_s3"));
            assertThat(off.state().get(c("w_lost_5"))).isEqualTo(1);
        }

        @Test
        void alwaysFeaturedTakesNoRateUpDraw() {
            RateTable always = ReferenceTables.table("always", Set.of(),
                    new Tier(5, TierBase.fixed(6_000), null, Set.of(),
                            new Distribution.RateUp(Ppm.ONE, null, List.of(FeaturedItem.of(ARIA, CHARACTER)), null)),
                    Tier.remainder(3, Distribution.uniform(WEAPONS_3)));

            assertThat(pull(always, PityState.EMPTY, 0).result().item()).isEqualTo(ARIA);
        }

        @Test
        void offRatePicksAPoolByWeightThenAnItemWithoutTheFeaturedOnes() {
            RateTable duo = ReferenceTables.multiFeatured();

            // pool draw 0-2 = standard (weight 3), 3 = rerun (weight 1)
            RollResult rerun = pull(duo, PityState.EMPTY, 0, 500_000, 3, 2).result();
            assertThat(rerun.item()).isEqualTo(item("char_h"));
            assertThat(rerun.pool()).isEqualTo(new PoolId("pool_winter_rerun_5"));

            // the standard pool has 9 items, but char_aria is featured, so 8 are left
            RollResult standard = pull(duo, PityState.EMPTY, 0, 500_000, 2, 7).result();
            assertThat(standard.item()).isEqualTo(item("char_h"));
            assertThat(standard.pool()).isEqualTo(new PoolId("pool_standard_5_full"));
            assertThatExceptionOfType(AssertionError.class)
                    .isThrownBy(() -> pull(duo, PityState.EMPTY, 0, 500_000, 2, 8))
                    .withMessageContaining("outside [0, 8)");
        }

        @Test
        void aFeaturedItemFromTheOffRatePoolCountsAsAWin() {
            RateTable inclusive = ReferenceTables.table("inclusive", Set.of(c("lost")),
                    new Tier(5, TierBase.fixed(6_000), null, Set.of(),
                            new Distribution.RateUp(new Ppm(500_000), new Guarantee(c("lost"), 1),
                                    List.of(FeaturedItem.of(ARIA, CHARACTER)),
                                    new OffRate(List.of(WeightedPool.of(STANDARD_5_FULL)), false))),
                    Tier.remainder(3, Distribution.uniform(WEAPONS_3)));

            PullOutcome outcome = pull(inclusive, state("lost", 0), 0, 500_000, 0);

            assertThat(outcome.result().item()).isEqualTo(ARIA);
            assertThat(outcome.result().featured()).isTrue();
            assertThat(outcome.result().branchPath()).containsExactly("off_rate");
            assertThat(outcome.state().get(c("lost"))).isZero();
        }
    }

    @Nested
    class Split {

        private final RateTable table = ReferenceTables.standardSplit();

        @Test
        void choosesABranchByShareAndCountsTheOthersMiss() {
            PullOutcome outcome = pull(table, PityState.EMPTY, 0, 500_000, 1);

            assertThat(outcome.result().item()).isEqualTo(item("wpn_s2"));
            assertThat(outcome.result().category()).isEqualTo(ReferenceTables.WEAPON);
            assertThat(outcome.result().branchPath()).containsExactly("weapon");
            assertThat(outcome.state()).isEqualTo(state("std_no_char_5", 1));
        }

        @Test
        void catchUpForcesTheBranch() {
            PullOutcome outcome = pull(table, state("std_no_char_5", 2), 0, 4);

            assertThat(outcome.result().item()).isEqualTo(item("char_e"));
            assertThat(outcome.result().branchPath()).containsExactly("character");
            assertThat(outcome.result().guaranteesUsed()).containsExactly(c("std_no_char_5"));
            assertThat(outcome.state()).isEqualTo(state("std_no_wpn_5", 1));
        }
    }

    @Nested
    class Targeted {

        private final RateTable table = ReferenceTables.limitedWeapon();

        @Test
        void pointsAtTheThresholdGiveTheTarget() {
            PullOutcome outcome = pull(table, state("w_fate", 1, "w_lost_5", 1), BOW, 0);

            assertThat(outcome.result().item()).isEqualTo(BOW);
            assertThat(outcome.result().featured()).isTrue();
            assertThat(outcome.result().guaranteesUsed()).containsExactly(c("w_fate"));
            assertThat(outcome.state()).isEqualTo(PityState.EMPTY);
        }

        @Test
        void theOtherFeaturedItemAddsAPoint() {
            PullOutcome outcome = pull(table, PityState.EMPTY, BOW, 0, 0, 0);

            assertThat(outcome.result().item()).isEqualTo(HALBERD);
            assertThat(outcome.state()).isEqualTo(state("w_fate", 1));
        }

        @Test
        void anOffRateResultAddsAPointAndALoss() {
            PullOutcome outcome = pull(table, PityState.EMPTY, BOW, 0, 750_000, 0);

            assertThat(outcome.result().item()).isEqualTo(item("wpn_s1"));
            assertThat(outcome.state()).isEqualTo(state("w_fate", 1, "w_lost_5", 1));
        }

        @Test
        void hittingTheTargetResetsThePoints() {
            PullOutcome outcome = pull(table, PityState.EMPTY, BOW, 0, 0, 1);

            assertThat(outcome.result().item()).isEqualTo(BOW);
            assertThat(outcome.state()).isEqualTo(PityState.EMPTY);
        }

        @Test
        void withoutATargetPointsStayAsTheyAre() {
            PullOutcome outcome = pull(table, state("w_fate", 1), 0, 0, 0);

            assertThat(outcome.result().item()).isEqualTo(HALBERD);
            assertThat(outcome.state()).isEqualTo(state("w_fate", 1));
        }

        @Test
        void rejectsATargetThatCantBeChosen() {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> PullEngine.pull(table, PityState.EMPTY, ScriptedRandom.of(), ARIA))
                    .withMessageContaining("char_aria can't be chosen as a target in rate table limited_weapon");
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> PullEngine.pull(
                            ReferenceTables.limitedCharacter(), PityState.EMPTY, ScriptedRandom.of(), ARIA));
        }
    }
}
