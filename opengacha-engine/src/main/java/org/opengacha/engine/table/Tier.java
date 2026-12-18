package org.opengacha.engine.table;

import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CounterKey;

/**
 * One rarity tier of a rate table.
 *
 * @param pity null for a tier without pity
 * @param resets counters set to 0 when this tier is hit, e.g. a 5★ also resets the 4★ counter
 * @param distribution how the item is chosen once this tier is hit
 */
public record Tier(
        int rarity, TierBase base, @Nullable PityRule pity, Set<CounterKey> resets, Distribution distribution) {

    public Tier {
        if (rarity < 0) {
            throw new IllegalArgumentException("Rarity must not be negative, got: " + rarity);
        }
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(distribution, "distribution");
        resets = Set.copyOf(resets);
    }

    /** The filler tier: no pity, no resets. */
    public static Tier remainder(int rarity, Distribution distribution) {
        return new Tier(rarity, TierBase.REMAINDER, null, Set.of(), distribution);
    }

    public boolean isRemainder() {
        return base instanceof TierBase.Remainder;
    }
}
