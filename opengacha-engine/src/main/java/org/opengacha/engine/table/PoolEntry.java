package org.opengacha.engine.table;

import java.util.Objects;
import org.opengacha.common.id.CategoryId;
import org.opengacha.common.id.ItemId;

/** One item in a pool, with its relative weight inside that pool. */
public record PoolEntry(ItemId item, CategoryId category, int weight) {

    public PoolEntry {
        Objects.requireNonNull(item, "item");
        Objects.requireNonNull(category, "category");
        if (weight < 1) {
            throw new IllegalArgumentException("Weight of " + item + " must be positive, got: " + weight);
        }
    }

    /** An entry with weight 1. */
    public static PoolEntry of(ItemId item, CategoryId category) {
        return new PoolEntry(item, category, 1);
    }
}
