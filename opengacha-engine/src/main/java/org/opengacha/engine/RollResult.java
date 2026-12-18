package org.opengacha.engine;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CategoryId;
import org.opengacha.common.id.CounterKey;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.PoolId;

/**
 * What one roll produced: facts only, no currency. This is the engine's part of a pull event; the
 * gacha service adds the IDs, banner, region and cost attribution.
 *
 * @param featured whether the item is one of the featured items of the distribution that picked it
 * @param branchPath the choices made below the tier: split branch IDs, then {@code featured} or
 *     {@code off_rate} for a rate-up; e.g. {@code [weapon, featured]}
 * @param pool the pool the item came from; null for a featured pick
 * @param guaranteesUsed counters whose guarantee forced a choice in this roll
 */
public record RollResult(
        int rarity,
        ItemId item,
        CategoryId category,
        boolean featured,
        List<String> branchPath,
        @Nullable PoolId pool,
        PityTrigger pityTriggered,
        List<CounterKey> guaranteesUsed) {

    public static final String FEATURED = "featured";
    public static final String OFF_RATE = "off_rate";

    public RollResult {
        Objects.requireNonNull(item, "item");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(pityTriggered, "pityTriggered");
        branchPath = List.copyOf(branchPath);
        guaranteesUsed = List.copyOf(guaranteesUsed);
    }

    public boolean guaranteeUsed() {
        return !guaranteesUsed.isEmpty();
    }
}
