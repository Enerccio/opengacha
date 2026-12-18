package org.opengacha.engine.table;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNoException;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.CategoryId;
import org.opengacha.common.id.CounterKey;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.common.id.PoolId;
import org.opengacha.common.id.RateTableId;
import org.opengacha.common.value.Ppm;

/** Plan 2.2: every rule has a table that breaks it. */
class RateTableValidationTest {

    private static final CategoryId CHAR = new CategoryId("character");
    private static final Pool POOL = pool("pool_a", "item_a", "item_b");
    private static final Pool FEATURED_ONLY = pool("pool_f", "item_f");
    private static final Distribution UNIFORM = Distribution.uniform(POOL);
    private static final Set<CounterKey> COUNTERS = Set.of(c("a"), c("b"), c("c"), c("d"), c("e"));

    @Test
    void referenceTablesAreValid() {
        assertThatNoException().isThrownBy(org.opengacha.engine.ReferenceTablesAccess::all);
    }

    @Test
    void tierStructure() {
        assertProblem("it has no tiers");
        assertProblem("exactly one tier must have base 'remainder', found 0",
                new Tier(5, TierBase.fixed(10), null, Set.of(), UNIFORM));
        assertProblem("exactly one tier must have base 'remainder', found 2",
                Tier.remainder(5, UNIFORM), Tier.remainder(3, UNIFORM));
        assertProblem("the remainder tier must be the lowest rarity, but tier 3 is below tier 5",
                Tier.remainder(5, UNIFORM), new Tier(3, TierBase.fixed(10), null, Set.of(), UNIFORM));
        assertProblem("tier 3 is defined more than once",
                new Tier(3, TierBase.fixed(10), null, Set.of(), UNIFORM), Tier.remainder(3, UNIFORM));
        assertProblem("the fixed base rates add up to 1100000 ppm, more than 1,000,000",
                new Tier(5, TierBase.fixed(600_000), null, Set.of(), UNIFORM),
                new Tier(4, TierBase.fixed(500_000), null, Set.of(), UNIFORM),
                Tier.remainder(3, UNIFORM));
        assertProblem("tier 3: the remainder tier cannot have pity",
                new Tier(3, TierBase.REMAINDER, PityRule.hard(c("a"), 10), Set.of(), UNIFORM));
    }

    @Test
    void counters() {
        assertProblem("tier 5: uses counter 'zzz', which the pity pool does not declare",
                top(PityRule.hard(c("zzz"), 90)), filler());
        assertProblem("tier 5: resets counter 'zzz', which the pity pool does not declare",
                new Tier(5, TierBase.fixed(10), null, Set.of(c("zzz")), UNIFORM), filler());
        assertProblem("tier 4: counter 'a' is already the pity counter of tier 5; each counter can have only one role",
                top(PityRule.hard(c("a"), 90)),
                new Tier(4, TierBase.fixed(10), PityRule.hard(c("a"), 10), Set.of(), UNIFORM),
                filler());
    }

    @Test
    void pity() {
        assertProblem("tier 5: pity has neither soft nor hard pity, so it does nothing",
                top(new PityRule(c("a"), null, new PityCurve.None())), filler());
        assertProblem("tier 5: soft pity starts at pull 90, which is not before hard pity at pull 90",
                top(new PityRule(c("a"), 90, new PityCurve.Linear(90, new Ppm(1)))), filler());
        assertProblem("tier 5: the pity table must end before hard pity at pull 10, but has an entry for pull 10",
                top(new PityRule(c("a"), 10, PityCurve.Table.of(Map.of(10, new Ppm(50))))), filler());
        assertProblem("tier 5: the pity table rate at pull 3 (10000ppm) is lower than at pull 2 (20000ppm)",
                top(new PityRule(c("a"), null, PityCurve.Table.of(Map.of(2, new Ppm(20_000), 3, new Ppm(10_000))))),
                filler());
        assertProblem("tier 5: the pity table rate at pull 2 (5ppm) is lower than the base rate (6000ppm)",
                top(new PityRule(c("a"), null, PityCurve.Table.of(Map.of(2, new Ppm(5))))), filler());
    }

    @Test
    void splits() {
        assertProblem("tier 5: a split needs at least two branches",
                top(Distribution.Split.of(branch("only", 1_000_000, null))), filler());
        assertProblem("tier 5: the branch shares add up to 900000 ppm, not 1,000,000",
                top(Distribution.Split.of(branch("x", 500_000, null), branch("y", 400_000, null))), filler());
        assertProblem("tier 5: branch 'x' is defined more than once",
                top(Distribution.Split.of(branch("x", 500_000, null), branch("x", 500_000, null))), filler());
        assertProblem("tier 5 > branch 'y': uses counter 'zzz', which the pity pool does not declare",
                top(Distribution.Split.of(branch("x", 500_000, null), branch("y", 500_000, new Guarantee(c("zzz"), 1)))),
                filler());
    }

    @Test
    void splitGuaranteesThatCanBeDueTogetherNeedAPriority() {
        List<Branch> branches = List.of(
                branch("x", 400_000, new Guarantee(c("a"), 2)),
                branch("y", 400_000, new Guarantee(c("b"), 2)),
                branch("z", 200_000, null));

        assertProblem("tier 5: the guarantees of branches 'x', 'y' can be due at the same time;"
                        + " mark the split as prioritized to let the first listed win",
                top(new Distribution.Split(branches, false)), filler());
        assertThatNoException().isThrownBy(() -> table(top(new Distribution.Split(branches, true)), filler()));
        // with two branches, only one guarantee is ever due
        assertThatNoException().isThrownBy(() -> table(top(Distribution.Split.of(
                branch("x", 500_000, new Guarantee(c("a"), 2)), branch("y", 500_000, new Guarantee(c("b"), 2)))),
                filler()));
    }

    @Test
    void rateUps() {
        List<FeaturedItem> featured = List.of(FeaturedItem.of(new ItemId("item_f"), CHAR));

        assertProblem("tier 5: the featured share is 100 %, so the off-rate pools would never be used",
                top(new Distribution.RateUp(Ppm.ONE, null, featured, OffRate.of(POOL))), filler());
        assertProblem("tier 5: the featured share is 100 %, so the guarantee could never trigger",
                top(new Distribution.RateUp(Ppm.ONE, new Guarantee(c("a"), 1), featured, null)), filler());
        assertProblem("tier 5: the featured share is below 100 %, so off-rate pools are required",
                top(new Distribution.RateUp(new Ppm(500_000), null, featured, null)), filler());
        assertProblem("tier 5: off-rate pool 'pool_f' has only featured items, so nothing is left after excluding them",
                top(new Distribution.RateUp(new Ppm(500_000), null, featured, OffRate.of(POOL, FEATURED_ONLY))),
                filler());
        assertProblem("tier 5: featured item item_f is listed more than once",
                top(new Distribution.RateUp(new Ppm(500_000), null,
                        List.of(featured.getFirst(), featured.getFirst()), OffRate.of(POOL))),
                filler());
        assertProblem("tier 5: counter 'a' is already the target points counter of tier 5; each counter can have only one role",
                top(new Distribution.Targeted(
                        new Distribution.RateUp(new Ppm(500_000), new Guarantee(c("a"), 1), featured, OffRate.of(POOL)),
                        c("a"), 1)),
                filler());
    }

    @Test
    void reportsEveryProblemAtOnce() {
        InvalidRateTableException exception = assertThatExceptionOfType(InvalidRateTableException.class)
                .isThrownBy(() -> table(
                        top(PityRule.hard(c("zzz"), 90)),
                        new Tier(4, TierBase.fixed(10), null, Set.of(c("yyy")), UNIFORM)))
                .actual();

        assertThat(exception.table()).isEqualTo(new RateTableId("test"));
        assertThat(exception.problems()).hasSize(3);
        assertThat(exception.getMessage())
                .startsWith("Rate table test is invalid:")
                .contains("found 0", "'zzz'", "'yyy'");
    }

    @Test
    void recordsCheckTheirOwnValues() {
        ItemId item = new ItemId("item_a");
        assertThatIllegalArgumentException().isThrownBy(() -> new Pool(new PoolId("empty"), List.of()))
                .withMessage("Pool empty has no items");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> Pool.of(new PoolId("dup"), PoolEntry.of(item, CHAR), PoolEntry.of(item, CHAR)))
                .withMessage("Pool dup lists item_a more than once");
        assertThatIllegalArgumentException().isThrownBy(() -> new PoolEntry(item, CHAR, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> new WeightedPool(POOL, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> new Guarantee(c("a"), 0));
        assertThatIllegalArgumentException().isThrownBy(() -> branch("x", 0, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new Distribution.RateUp(Ppm.ZERO, null,
                List.of(FeaturedItem.of(item, CHAR)), OffRate.of(POOL)));
        assertThatIllegalArgumentException().isThrownBy(() -> new Distribution.RateUp(new Ppm(1), null,
                List.of(), OffRate.of(POOL)));
        assertThatIllegalArgumentException().isThrownBy(() -> new Distribution.Targeted(
                new Distribution.RateUp(Ppm.ONE, null, List.of(FeaturedItem.of(item, CHAR)), null), c("a"), 0));
        assertThatIllegalArgumentException().isThrownBy(() -> new Distribution.Uniform(List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> new PityRule(c("a"), 0, new PityCurve.None()));
        assertThatIllegalArgumentException().isThrownBy(() -> Tier.remainder(-1, UNIFORM));
    }

    private static Tier top(PityRule pity) {
        return new Tier(5, TierBase.fixed(6_000), pity, Set.of(), UNIFORM);
    }

    private static Tier top(Distribution distribution) {
        return new Tier(5, TierBase.fixed(6_000), null, Set.of(), distribution);
    }

    private static Tier filler() {
        return Tier.remainder(3, UNIFORM);
    }

    private static Branch branch(String id, int share, Guarantee guarantee) {
        return new Branch(new BranchId(id), new Ppm(share), guarantee, UNIFORM);
    }

    private static RateTable table(Tier... tiers) {
        return new RateTable(new RateTableId("test"), 1, new PityPoolId("test"), COUNTERS, List.of(tiers));
    }

    private static void assertProblem(String problem, Tier... tiers) {
        assertThatExceptionOfType(InvalidRateTableException.class)
                .isThrownBy(() -> table(tiers))
                .satisfies(exception -> assertThat(exception.problems()).contains(problem));
    }

    private static Pool pool(String id, String... items) {
        return new Pool(new PoolId(id), Arrays.stream(items).map(i -> PoolEntry.of(new ItemId(i), CHAR)).toList());
    }

    private static CounterKey c(String key) {
        return new CounterKey(key);
    }
}
