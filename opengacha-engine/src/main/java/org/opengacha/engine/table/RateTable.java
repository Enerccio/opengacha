package org.opengacha.engine.table;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.opengacha.common.id.CounterKey;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.common.id.RateTableId;

/**
 * One version of a rate table: its tiers, each with pity and a distribution. Immutable, and checked
 * when built; an impossible table throws {@link InvalidRateTableException}.
 *
 * @param counters the counters of the pity pool; every counter the table uses must be one of them
 * @param tiers the tiers, kept ordered from the highest rarity down
 */
public record RateTable(RateTableId id, int version, PityPoolId pityPool, Set<CounterKey> counters, List<Tier> tiers) {

    public RateTable {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(pityPool, "pityPool");
        if (version < 1) {
            throw new IllegalArgumentException("Rate table version must be 1 or later, got: " + version);
        }
        counters = Set.copyOf(counters);
        List<Tier> sorted = new ArrayList<>(tiers);
        sorted.sort(Comparator.comparingInt(Tier::rarity).reversed());
        tiers = List.copyOf(sorted);
        RateTableValidator.validate(id, counters, tiers);
    }

    /** The tier of the given rarity. */
    public Tier tier(int rarity) {
        return tiers.stream()
                .filter(tier -> tier.rarity() == rarity)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Rate table " + id + " has no tier " + rarity));
    }

    /** The items a player can choose as a target, from every targeted distribution in the table. */
    public Set<ItemId> targetableItems() {
        Set<ItemId> items = new LinkedHashSet<>();
        targeted().forEach(targeted -> items.addAll(targeted.inner().featuredItems()));
        return items;
    }

    /** Every targeted distribution in the table. */
    public List<Distribution.Targeted> targeted() {
        List<Distribution.Targeted> found = new ArrayList<>();
        tiers.forEach(tier -> collectTargeted(tier.distribution(), found));
        return found;
    }

    private static void collectTargeted(Distribution distribution, List<Distribution.Targeted> found) {
        switch (distribution) {
            case Distribution.Targeted targeted -> found.add(targeted);
            case Distribution.Split split -> split.branches().forEach(branch -> collectTargeted(branch.then(), found));
            case Distribution.RateUp rateUp -> {}
            case Distribution.Uniform uniform -> {}
        }
    }
}
