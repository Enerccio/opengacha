package org.opengacha.engine;

import java.util.List;
import java.util.Optional;
import org.opengacha.common.id.ItemId;

/**
 * The exact odds of the next pull, by tier and by item. Items that can't come up (for example
 * off-rate items while a guarantee is due) are not listed.
 *
 * @param tiers from the highest rarity down
 * @param items by rarity (highest first), then probability (highest first), then item ID
 */
public record ProbabilityTable(List<TierProbability> tiers, List<ItemProbability> items) {

    public ProbabilityTable {
        tiers = List.copyOf(tiers);
        items = List.copyOf(items);
    }

    public Fraction tier(int rarity) {
        return tiers.stream()
                .filter(tier -> tier.rarity() == rarity)
                .map(TierProbability::probability)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No tier " + rarity));
    }

    public Optional<ItemProbability> item(ItemId item) {
        return items.stream().filter(row -> row.item().equals(item)).findFirst();
    }

    /** The sum over all items; exactly 1 for a valid table. */
    public Fraction total() {
        return items.stream().map(ItemProbability::probability).reduce(Fraction.ZERO, Fraction::plus);
    }
}
