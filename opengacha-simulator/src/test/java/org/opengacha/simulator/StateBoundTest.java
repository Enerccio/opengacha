package org.opengacha.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.opengacha.engine.ReferenceRules;
import org.opengacha.engine.ReferenceTables;
import org.opengacha.engine.event.Funding;
import org.opengacha.engine.rules.ItemCatalog;
import org.opengacha.engine.run.PullSetup;
import org.opengacha.engine.table.RateTable;

/** The state limit for exact analysis, and the simulated fallback. */
class StateBoundTest {

    private static final List<Funding> PAID = List.of(Funding.of("premium_paid", 160));

    private static PullSetup setup(RateTable table) {
        return new PullSetup(ReferenceRules.LIMITED_BANNER, table, null, ItemCatalog.NONE);
    }

    @Test
    void boundIsTheProductOfTheCountersRanges() {
        StateBound bound = StateBound.of(ReferenceTables.limitedCharacter());

        // since_5: hard pity at 90 (soft pity saturates at pull 90 too); since_4: hard 10; two 50/50 flags
        assertThat(bound.counters()).containsEntry("since_5", 90).containsEntry("since_4", 10)
                .containsEntry("lost_5050", 2).containsEntry("lost_4_5050", 2);
        assertThat(bound.states()).isEqualTo(90L * 10 * 2 * 2);
        assertThat(bound.describe()).startsWith("since_5 (90) × since_4 (10)");
        assertThat(ExactAnalysis.of(setup(ReferenceTables.limitedCharacter()), PAID, null).states())
                .isLessThanOrEqualTo((int) bound.states());
    }

    @Test
    void analysisOverTheLimitIsRefusedBeforeBuilding() {
        assertThatExceptionOfType(StateLimitException.class)
                .isThrownBy(() -> ExactAnalysis.of(setup(ReferenceTables.limitedCharacter()), PAID, null, 1_000))
                .satisfies(e -> {
                    assertThat(e.limit()).isEqualTo(1_000);
                    assertThat(e.bound().states()).isEqualTo(3_600);
                    assertThat(e.getMessage()).contains("limited_char", "3600", "since_5 (90)", "long_run_rates: simulated");
                });
    }

    @Test
    void provenWorstCaseMatchesTheExactOne() {
        for (RateTable table : List.of(ReferenceTables.limitedCharacter(), ReferenceTables.spark())) {
            PullsToGoal exact = ExactAnalysis.of(setup(table), PAID, null).pullsTo(ExactAnalysisTest.FEATURED_5);
            assertThat(SimulatedAnalysis.featuredWorstCase(table)).as(table.id().value()).isEqualTo(exact.worstCase());
        }
    }

    @Test
    void simulatedRatesAgreeWithExactOnesWithinTheirMargin() {
        RateTable table = ReferenceTables.limitedCharacter();
        ExactAnalysis exact = ExactAnalysis.of(setup(table), PAID, null);
        SimulatedAnalysis simulated = SimulatedAnalysis.of(setup(table), PAID, 300, 2_000, 42);

        assertThat(simulated.pullsPerPlayer()).as("past four worst cases").isEqualTo(2_000);
        for (int rarity = 3; rarity <= 5; rarity++) {
            double margin = simulated.tierRateMargin(rarity);
            assertThat(margin).as("margin of %d★", rarity).isPositive().isLessThan(0.01);
            // the horizon starts from no pity, so allow the margin plus a small start-up bias
            assertThat(simulated.tierRate(rarity)).as("%d★", rarity)
                    .isCloseTo(exact.tierRate(rarity), org.assertj.core.api.Assertions.within(2 * margin + 0.001));
        }
        PullsToGoal featured = simulated.pullsToFeatured();
        assertThat(featured.worstCase()).hasValue(180);
        assertThat(featured.expected()).isCloseTo(exact.pullsTo(ExactAnalysisTest.FEATURED_5).expected(),
                org.assertj.core.api.Assertions.within(5.0));
        assertThat(SimulatedAnalysis.of(setup(table), PAID, 300, 2_000, 42).report()).isEqualTo(simulated.report());
    }
}
