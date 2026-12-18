package org.opengacha.engine.table;

import java.util.List;
import java.util.Objects;

/** A pool in a weighted list of pools. The weight chooses the pool; the pool's own weights then choose the item. */
public record WeightedPool(Pool pool, int weight) {

    public WeightedPool {
        Objects.requireNonNull(pool, "pool");
        if (weight < 1) {
            throw new IllegalArgumentException("Weight of pool " + pool.id() + " must be positive, got: " + weight);
        }
    }

    /** A pool with weight 1. */
    public static WeightedPool of(Pool pool) {
        return new WeightedPool(pool, 1);
    }

    static List<WeightedPool> requireValid(List<WeightedPool> pools, String what) {
        List<WeightedPool> copy = List.copyOf(pools);
        if (copy.isEmpty()) {
            throw new IllegalArgumentException(what + " needs at least one pool");
        }
        long total = copy.stream().mapToLong(WeightedPool::weight).sum();
        if (total > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Total pool weight of " + what + " is too large: " + total);
        }
        return copy;
    }
}
