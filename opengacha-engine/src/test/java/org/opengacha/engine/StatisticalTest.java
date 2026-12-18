package org.opengacha.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.opengacha.engine.ReferenceTables.ARIA;
import static org.opengacha.engine.ReferenceTables.BOW;
import static org.opengacha.engine.ReferenceTables.state;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.value.Ppm;
import org.opengacha.engine.table.PityCurve;
import org.opengacha.engine.table.RateTable;
import org.opengacha.testing.SeededRandom;

/**
 * Plan 2.7: seeded runs checked against the exact odds and against an independent calculation.
 * Seeds are fixed, so the results are the same on every run.
 */
class StatisticalTest {

    private static final int SAMPLES = 200_000;

    static Stream<Arguments> fixedStates() {
        return Stream.of(
                Arguments.of("limited, fresh", ReferenceTables.limitedCharacter(), PityState.EMPTY, null),
                Arguments.of("limited, soft pity, guarantee due", ReferenceTables.limitedCharacter(),
                        state("since_5", 80, "lost_5050", 1, "since_4", 5), null),
                Arguments.of("weapon, targeted", ReferenceTables.limitedWeapon(), state("w_since_5", 66), BOW),
                Arguments.of("standard split, catch-up due", ReferenceTables.standardSplit(),
                        state("std_since_5", 85, "std_no_wpn_5", 2), null),
                Arguments.of("two featured, weighted off-rate", ReferenceTables.multiFeatured(), state("since_5", 78), null),
                Arguments.of("spark", ReferenceTables.spark(), PityState.EMPTY, null));
    }

    /** Pulls from the same state, so every pull has the same odds: a chi-squared goodness-of-fit test. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("fixedStates")
    void randomPullsMatchTheExactOdds(String name, RateTable table, PityState state, @Nullable ItemId target) {
        SeededRandom random = new SeededRandom(name.hashCode());
        Map<ItemId, Integer> counts = new HashMap<>();
        for (int i = 0; i < SAMPLES; i++) {
            counts.merge(PullEngine.pull(table, state, random, target).result().item(), 1, Integer::sum);
        }

        List<ItemProbability> odds = Probabilities.current(table, state, target).items();
        assertThat(counts.keySet()).as("only items with a positive probability come up")
                .isSubsetOf(odds.stream().map(ItemProbability::item).toList());

        double chiSquared = 0;
        int cells = 0;
        double pooledExpected = 0;
        double pooledObserved = 0;
        for (ItemProbability row : odds) {
            double expected = row.probability().toDouble() * SAMPLES;
            int observed = counts.getOrDefault(row.item(), 0);
            if (expected < 5) {
                pooledExpected += expected;
                pooledObserved += observed;
                continue;
            }
            chiSquared += Math.pow(observed - expected, 2) / expected;
            cells++;
        }
        if (pooledExpected >= 5) {
            chiSquared += Math.pow(pooledObserved - pooledExpected, 2) / pooledExpected;
            cells++;
        }
        assertThat(chiSquared).as("chi-squared over %s cells", cells).isLessThan(criticalValue(cells - 1));
    }

    @Test
    void consolidatedRateMatchesTheIndependentCalculation() {
        RateTable table = ReferenceTables.limitedCharacter();
        int pulls = 1_000_000;
        List<PullOutcome> run = PullEngine.pullMany(table, PityState.EMPTY, new SeededRandom(2027), pulls, null);

        int fiveStars = 0;
        int featured = 0;
        int sinceFive = 0;
        int sinceFourOrBetter = 0;
        boolean lostLast = false;
        for (PullOutcome outcome : run) {
            RollResult result = outcome.result();
            sinceFive++;
            sinceFourOrBetter++;
            if (result.rarity() >= 4) {
                assertThat(sinceFourOrBetter).as("4★-or-better hard pity").isLessThanOrEqualTo(10);
                sinceFourOrBetter = 0;
            }
            if (result.rarity() == 5) {
                assertThat(sinceFive).as("5★ hard pity").isLessThanOrEqualTo(90);
                sinceFive = 0;
                fiveStars++;
                if (lostLast) {
                    assertThat(result.item()).as("guarantee after a lost 50/50").isEqualTo(ARIA);
                }
                lostLast = !result.featured();
                if (result.featured()) {
                    featured++;
                }
            }
        }

        double expectedRate = 1 / expectedPullsToHit(6_000, new PityCurve.Linear(74, new Ppm(60_000)), 90);
        assertThat(expectedRate).isCloseTo(0.01605, within(0.0001)); // the commonly cited 1.6 %
        assertThat((double) fiveStars / pulls).isCloseTo(expectedRate, within(expectedRate * 0.02));
        // 50/50 with a guarantee after one loss: two featured results for every off-rate one
        assertThat((double) featured / fiveStars).isCloseTo(2.0 / 3, within(0.01));
    }

    @Test
    void sparkTableKeepsFlatRatesWithoutGuarantees() {
        int pulls = 300_000;
        List<PullOutcome> run = PullEngine.pullMany(ReferenceTables.spark(), PityState.EMPTY, new SeededRandom(9), pulls, null);

        long fiveStars = run.stream().filter(outcome -> outcome.result().rarity() == 5).count();
        long featured = run.stream().filter(outcome -> outcome.result().featured()).count();
        assertThat((double) fiveStars / pulls).isCloseTo(0.04, within(0.001));
        assertThat((double) featured / fiveStars).isCloseTo(0.5, within(0.015));
        assertThat(run).allSatisfy(outcome -> assertThat(outcome.state()).isEqualTo(PityState.EMPTY));
    }

    @Test
    void targetedWeaponReachesTheTargetWithinTwoTopTierResults() {
        List<PullOutcome> run = PullEngine.pullMany(
                ReferenceTables.limitedWeapon(), PityState.EMPTY, new SeededRandom(11), 300_000, BOW);

        int missesInARow = 0;
        for (PullOutcome outcome : run) {
            if (outcome.result().rarity() == 5) {
                if (outcome.result().item().equals(BOW)) {
                    missesInARow = 0;
                } else {
                    missesInARow++;
                    assertThat(missesInARow).as("one point is enough for the next 5★ to be the target").isEqualTo(1);
                }
            }
        }
    }

    /** E[pulls until the tier is hit] = Σ P(not hit in the first n−1 pulls), from the curve alone. */
    private static double expectedPullsToHit(int base, PityCurve curve, int hard) {
        double expected = 0;
        double notYet = 1;
        for (int pull = 1; pull <= hard; pull++) {
            expected += notYet;
            double rate = pull >= hard ? 1 : curve.rate(new Ppm(base), pull).value() / 1_000_000.0;
            notYet *= 1 - rate;
        }
        return expected;
    }

    /** Wilson–Hilferty approximation of the chi-squared critical value at p = 0.0001. */
    private static double criticalValue(int degreesOfFreedom) {
        double z = 3.719;
        double k = degreesOfFreedom;
        return k * Math.pow(1 - 2 / (9 * k) + z * Math.sqrt(2 / (9 * k)), 3);
    }
}
