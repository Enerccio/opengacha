package org.opengacha.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CategoryId;
import org.opengacha.common.id.CounterKey;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.PoolId;
import org.opengacha.common.value.Ppm;
import org.opengacha.engine.table.Branch;
import org.opengacha.engine.table.Distribution;
import org.opengacha.engine.table.FeaturedItem;
import org.opengacha.engine.table.Guarantee;
import org.opengacha.engine.table.OffRate;
import org.opengacha.engine.table.PoolEntry;
import org.opengacha.engine.table.RateTable;
import org.opengacha.engine.table.Tier;
import org.opengacha.engine.table.WeightedPool;

/**
 * One roll. Every weighted choice goes through the {@link Chooser}, so the same code draws a random
 * pull and enumerates exact probabilities.
 *
 * <p>Guarantee checks read the counters as they were before the pull; updates go to the new state.
 */
final class Roller {

    private record Picked(ItemId item, CategoryId category, boolean featured, @Nullable PoolId pool) {}

    private final RateTable table;
    private final PityState before;
    private final @Nullable ItemId target;
    private final Chooser chooser;
    private final Map<CounterKey, Integer> after;
    private final List<String> path = new ArrayList<>();
    private final List<CounterKey> guaranteesUsed = new ArrayList<>();

    private Roller(RateTable table, PityState before, @Nullable ItemId target, Chooser chooser) {
        this.table = table;
        this.before = before;
        this.target = target;
        this.chooser = chooser;
        this.after = new HashMap<>(before.values());
    }

    static PullOutcome roll(RateTable table, PityState state, @Nullable ItemId target, Chooser chooser) {
        return new Roller(table, state, target, chooser).run();
    }

    private PullOutcome run() {
        TierRates rates = TierRates.of(table, before);
        int index = chooser.choose(rates.rates());
        Tier hit = table.tiers().get(index);

        for (Tier tier : table.tiers()) {
            if (tier.pity() != null) {
                CounterKey counter = tier.pity().counter();
                after.put(counter, before.get(counter) + 1);
            }
        }
        for (CounterKey reset : hit.resets()) {
            after.put(reset, 0);
        }

        Picked picked = walk(hit.distribution());
        RollResult result = new RollResult(
                hit.rarity(),
                picked.item(),
                picked.category(),
                picked.featured(),
                path,
                picked.pool(),
                rates.triggers()[index],
                guaranteesUsed);
        return new PullOutcome(result, new PityState(after));
    }

    private Picked walk(Distribution distribution) {
        return switch (distribution) {
            case Distribution.Uniform uniform -> fromPools(uniform.pools(), Set.of(), Set.of());
            case Distribution.Split split -> split(split);
            case Distribution.RateUp rateUp -> rateUp(rateUp);
            case Distribution.Targeted targeted -> targeted(targeted);
        };
    }

    private Picked split(Distribution.Split split) {
        Branch chosen = null;
        for (Branch branch : split.branches()) {
            if (isDue(branch.guarantee())) {
                chosen = branch;
                guaranteesUsed.add(branch.guarantee().counter());
                break;
            }
        }
        if (chosen == null) {
            int[] shares = split.branches().stream().mapToInt(branch -> branch.share().value()).toArray();
            chosen = split.branches().get(chooser.choose(shares));
        }
        for (Branch branch : split.branches()) {
            Guarantee guarantee = branch.guarantee();
            if (guarantee != null) {
                after.put(guarantee.counter(), branch == chosen ? 0 : before.get(guarantee.counter()) + 1);
            }
        }
        path.add(chosen.id().value());
        return walk(chosen.then());
    }

    private Picked rateUp(Distribution.RateUp rateUp) {
        Guarantee guarantee = rateUp.guarantee();
        boolean featuredBranch;
        if (isDue(guarantee)) {
            featuredBranch = true;
            guaranteesUsed.add(guarantee.counter());
        } else {
            int share = rateUp.featuredShare().value();
            featuredBranch = chooser.choose(new int[] {share, Ppm.SCALE - share}) == 0;
        }
        Picked picked;
        if (featuredBranch) {
            path.add(RollResult.FEATURED);
            picked = featured(rateUp);
        } else {
            path.add(RollResult.OFF_RATE);
            OffRate offRate = Objects.requireNonNull(rateUp.offRate(), "offRate");
            Set<ItemId> featured = rateUp.featuredItems();
            picked = fromPools(offRate.pools(), offRate.excludeFeatured() ? featured : Set.of(), featured);
        }
        if (guarantee != null) {
            after.put(guarantee.counter(), picked.featured() ? 0 : before.get(guarantee.counter()) + 1);
        }
        return picked;
    }

    private Picked targeted(Distribution.Targeted targeted) {
        Distribution.RateUp inner = targeted.inner();
        if (target == null || !inner.featuredItems().contains(target)) {
            return rateUp(inner);
        }
        int points = before.get(targeted.points());
        if (points >= targeted.pointsToGuarantee()) {
            guaranteesUsed.add(targeted.points());
            path.add(RollResult.FEATURED);
            Guarantee guarantee = inner.guarantee();
            if (guarantee != null) {
                after.put(guarantee.counter(), 0);
            }
            after.put(targeted.points(), 0);
            FeaturedItem item = inner.featured().stream()
                    .filter(entry -> entry.item().equals(target))
                    .findFirst()
                    .orElseThrow();
            return new Picked(item.item(), item.category(), true, null);
        }
        Picked picked = rateUp(inner);
        after.put(targeted.points(), picked.item().equals(target) ? 0 : points + 1);
        return picked;
    }

    private Picked featured(Distribution.RateUp rateUp) {
        List<FeaturedItem> featured = rateUp.featured();
        int[] weights = featured.stream().mapToInt(FeaturedItem::weight).toArray();
        FeaturedItem item = featured.get(chooser.choose(weights));
        return new Picked(item.item(), item.category(), true, null);
    }

    private Picked fromPools(List<WeightedPool> pools, Set<ItemId> excluded, Set<ItemId> featured) {
        int[] poolWeights = new int[pools.size()];
        for (int i = 0; i < pools.size(); i++) {
            poolWeights[i] = pools.get(i).pool().without(excluded).isEmpty() ? 0 : pools.get(i).weight();
        }
        WeightedPool pool = pools.get(chooser.choose(poolWeights));
        List<PoolEntry> entries = pool.pool().without(excluded);
        PoolEntry entry = entries.get(chooser.choose(entries.stream().mapToInt(PoolEntry::weight).toArray()));
        return new Picked(entry.item(), entry.category(), featured.contains(entry.item()), pool.pool().id());
    }

    private boolean isDue(@Nullable Guarantee guarantee) {
        return guarantee != null && before.get(guarantee.counter()) >= guarantee.afterLosses();
    }
}
