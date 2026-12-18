package org.opengacha.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.opengacha.engine.ReferenceTables.BOW;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.RateTableId;
import org.opengacha.common.value.Ppm;
import org.opengacha.engine.ReferenceRules;
import org.opengacha.engine.ReferenceTables;
import org.opengacha.engine.RollResult;
import org.opengacha.engine.event.Funding;
import org.opengacha.engine.rules.ItemCatalog;
import org.opengacha.engine.run.PullSetup;
import org.opengacha.engine.table.PityCurve;
import org.opengacha.engine.table.RateTable;

/** Plan 3.4: exact long-run figures, checked against values that can be derived by hand. */
class ExactAnalysisTest {

    private static final List<Funding> PAID = List.of(Funding.of("premium_paid", 160));
    private static final double PRECISION = 1e-9;
    static final java.util.function.Predicate<RollResult> FEATURED_5 = result -> result.rarity() == 5 && result.featured();

    private static PullSetup setup(RateTable table) {
        return new PullSetup(ReferenceRules.LIMITED_BANNER, table, null, ItemCatalog.NONE);
    }

    @Test
    void consolidatedRateMatchesTheRenewalFormula() {
        ExactAnalysis analysis = ExactAnalysis.of(setup(ReferenceTables.limitedCharacter()), PAID, null);

        double expectedPulls = expectedPullsToHit(6_000, new PityCurve.Linear(74, new Ppm(60_000)), 90);
        assertThat(analysis.tierRate(5)).isCloseTo(1 / expectedPulls, within(PRECISION));
        assertThat(analysis.tierRate(5)).isCloseTo(0.016052, within(0.000001));
        assertThat(analysis.featuredShare(5)).as("50/50 with a guarantee after one loss").isCloseTo(2.0 / 3, within(PRECISION));
        assertThat(analysis.tierRate(5) + analysis.tierRate(4) + analysis.tierRate(3)).isCloseTo(1, within(PRECISION));
        assertThat(analysis.tierRate(4)).as("4★ with hard pity at 10").isBetween(0.10, 0.15);
        assertThat(analysis.itemRates().stream().mapToDouble(ItemRate::rate).sum()).isCloseTo(1, within(PRECISION));
        assertThat(analysis.itemRates().getFirst().item()).isEqualTo(ReferenceTables.ARIA);
        assertThat(analysis.states()).isLessThanOrEqualTo(90 * 10 * 2 * 2);
    }

    @Test
    void pullsToTheFeaturedItem() {
        ExactAnalysis analysis = ExactAnalysis.of(setup(ReferenceTables.limitedCharacter()), PAID, null);

        PullsToGoal featured = analysis.pullsTo(FEATURED_5);
        double expectedPulls = expectedPullsToHit(6_000, new PityCurve.Linear(74, new Ppm(60_000)), 90);
        // half the time the first 5★ is featured; otherwise a second, guaranteed one is needed
        assertThat(featured.expected()).isCloseTo(1.5 * expectedPulls, within(1e-6));
        assertThat(featured.worstCase()).hasValue(180);
        assertThat(featured.median()).isBetween(70, 90);
        assertThat(featured.p99()).isLessThanOrEqualTo(180);
    }

    @Test
    void targetedWeaponReachesTheTargetWithinTwoSaturatedSoftPities() {
        ExactAnalysis analysis = ExactAnalysis.of(setup(ReferenceTables.limitedWeapon()), PAID, BOW);

        // soft pity reaches 100 % at pull 77 (0.7 % + 15 × 7 %), before hard pity at 80;
        // one point is enough, so the second top-tier result is the target
        assertThat(analysis.pullsTo(result -> result.item().equals(BOW)).worstCase()).hasValue(2 * 77);
        assertThat(analysis.featuredShare(5)).isGreaterThan(0.75);
    }

    @Test
    void sparkTableHasFlatRatesAndNoWorstCase() {
        ExactAnalysis analysis = ExactAnalysis.of(setup(ReferenceTables.spark()), PAID, null);

        assertThat(analysis.states()).isEqualTo(1);
        assertThat(analysis.tierRate(5)).isCloseTo(0.04, within(PRECISION));
        assertThat(analysis.featuredShare(5)).isCloseTo(0.5, within(PRECISION));
        PullsToGoal featured = analysis.pullsTo(RollResult::featured);
        assertThat(featured.expected()).isCloseTo(50, within(1e-6)); // geometric, p = 2 %
        assertThat(featured.median()).isEqualTo(35); // 1 - 0.98^n >= 0.5
        assertThat(featured.worstCase()).isEmpty();
    }

    @Test
    void splitCatchUpKeepsCategoriesEven() {
        ExactAnalysis analysis = ExactAnalysis.of(setup(ReferenceTables.standardSplit()), PAID, null);

        double weapons = analysis.itemRates().stream()
                .filter(rate -> rate.rarity() == 5 && rate.category().equals(ReferenceTables.WEAPON))
                .mapToDouble(ItemRate::rate)
                .sum();
        assertThat(weapons / analysis.tierRate(5)).isCloseTo(0.5, within(PRECISION));
    }

    @Test
    void expectedRewardsPerPullIncludeSecondaryRolls() {
        ExactAnalysis analysis = ExactAnalysis.of(ReferenceRules.limitedSetup(), PAID, null);
        double five = analysis.tierRate(5);
        double four = analysis.tierRate(4);
        double three = analysis.tierRate(3);
        Map<CurrencyId, Double> currency = analysis.currencyPerPull();

        assertThat(currency.get(new CurrencyId("spark_limited"))).isCloseTo(1, within(PRECISION));
        assertThat(currency.get(new CurrencyId("exchange_star"))).isCloseTo(10 * five + 2 * four, within(PRECISION));
        assertThat(currency.get(new CurrencyId("exchange_dust"))).isCloseTo(15 * three, within(PRECISION));
        // consolation: every pull below 5★ rolls the cosmetic table, which hits 2 % of the time
        assertThat(currency.get(new CurrencyId("cosmetic_token"))).isCloseTo((1 - five) * 0.02, within(PRECISION));

        SecondaryRate cosmetic = analysis.secondaryRates().getFirst();
        assertThat(cosmetic.table()).isEqualTo(new RateTableId("cosmetic_roll"));
        assertThat(cosmetic.triggerRate()).isCloseTo(1 - five, within(PRECISION));
        ItemRate cosB = cosmetic.items().stream().filter(rate -> rate.item().equals(new ItemId("cos_b"))).findFirst().orElseThrow();
        assertThat(cosB.rate()).isCloseTo((1 - five) * 0.02 / 3, within(PRECISION));
    }

    @Test
    void rewardsDependOnFunding() {
        ExactAnalysis ticket = ExactAnalysis.of(ReferenceRules.limitedSetup(), List.of(Funding.of("ticket_event", 1)), null);

        assertThat(ticket.currencyPerPull()).doesNotContainKey(new CurrencyId("spark_limited"));
        assertThat(ticket.currencyPerPull()).containsKey(new CurrencyId("exchange_dust"));
    }

    /** E[pulls until the tier is hit] = Σ P(not hit in the first n−1 pulls), from the curve alone. */
    static double expectedPullsToHit(int base, PityCurve curve, int hard) {
        double expected = 0;
        double notYet = 1;
        for (int pull = 1; pull <= hard; pull++) {
            expected += notYet;
            double rate = pull >= hard ? 1 : curve.rate(new Ppm(base), pull).value() / 1_000_000.0;
            notYet *= 1 - rate;
        }
        return expected;
    }
}
