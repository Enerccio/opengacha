package org.opengacha.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.engine.ReferenceRules;
import org.opengacha.engine.ReferenceTables;
import org.opengacha.engine.RollResult;
import org.opengacha.engine.event.Funding;
import org.opengacha.engine.rules.ItemCatalog;
import org.opengacha.engine.run.PullSetup;

/** Plan 3.5: Monte Carlo agrees with the exact figures, and is reproducible. */
class MonteCarloTest {

    private static final List<Funding> PAID = List.of(Funding.of("premium_paid", 160));

    @Test
    void agreesWithTheExactAnalysis() {
        PullSetup setup = ReferenceRules.limitedSetup();
        ExactAnalysis exact = ExactAnalysis.of(setup, PAID, null);
        // long horizons, so the fresh start barely shows in the rates (about 0.4 top-tier hits per player)
        MonteCarloReport simulated = MonteCarlo.run(setup, PAID, null, 250, 4_000, 2027, ExactAnalysisTest.FEATURED_5);

        assertThat(simulated.pulls()).isEqualTo(1_000_000);
        for (int rarity = 3; rarity <= 5; rarity++) {
            assertThat(simulated.tierRate(rarity)).as("tier %s", rarity)
                    .isCloseTo(exact.tierRate(rarity), within(exact.tierRate(rarity) * 0.03));
        }
        assertThat(simulated.featuredShare(5)).isCloseTo(exact.featuredShare(5), within(0.015));
        for (CurrencyId currency : exact.currencyPerPull().keySet()) {
            double expected = exact.currencyPerPull().get(currency);
            assertThat(simulated.currencyPerPull(currency)).as("%s per pull", currency)
                    .isCloseTo(expected, within(expected * 0.05));
        }
        ItemId cosA = new ItemId("cos_a");
        double cosmetic = exact.secondaryRates().getFirst().items().stream()
                .filter(rate -> rate.item().equals(cosA)).findFirst().orElseThrow().rate();
        assertThat(simulated.secondaryItemRate(cosA)).isCloseTo(cosmetic, within(cosmetic * 0.1));

        PullsToGoal toFeatured = exact.pullsTo(ExactAnalysisTest.FEATURED_5);
        assertThat(simulated.neverReachedGoal()).isZero();
        assertThat(simulated.meanPullsToGoal().orElseThrow()).isCloseTo(toFeatured.expected(), within(toFeatured.expected() * 0.03));
        assertThat(simulated.pullsToGoalPercentile(1.0)).isLessThanOrEqualTo(toFeatured.worstCase().orElseThrow());
        assertThat(simulated.pullsToGoalPercentile(0.5)).isCloseTo(toFeatured.median(), within(3));
    }

    @Test
    void sameSeedGivesTheSameReport() {
        PullSetup setup = new PullSetup(ReferenceRules.LIMITED_BANNER, ReferenceTables.limitedWeapon(), null, ItemCatalog.NONE);

        MonteCarloReport first = MonteCarlo.run(setup, PAID, ReferenceTables.BOW, 300, 200, 5, RollResult::featured);
        MonteCarloReport second = MonteCarlo.run(setup, PAID, ReferenceTables.BOW, 300, 200, 5, RollResult::featured);
        MonteCarloReport other = MonteCarlo.run(setup, PAID, ReferenceTables.BOW, 300, 200, 6, RollResult::featured);

        assertThat(first).isEqualTo(second);
        assertThat(first).isNotEqualTo(other);
    }

    @Test
    void rejectsAnEmptyRun() {
        assertThatIllegalArgumentException().isThrownBy(
                () -> MonteCarlo.run(ReferenceRules.limitedSetup(), PAID, null, 0, 10, 1, RollResult::featured));
    }
}
